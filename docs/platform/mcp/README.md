# mirel 共通 MCP 基盤の設計案（MIREL#3566）

2026-12-18 ｜ 設計レビュー用 ｜ 初回の対象は読み取り専用の実証

## 利用者と境界

CLI と外部の MCP ホストが同じエンドポイントから、現在の利用者とテナントに許可されたツールだけを取得・実行する。アプリは業務処理と対象資産の認可を担う。通信、本人確認、権限の共通部分、監査、負荷制御は共通化する。Mira が外部ツールを呼び出すクライアント機能は別に扱う。

```mermaid
flowchart LR
  CLI --> HTTP["POST /mcp"]
  Host["外部 MCP ホスト"] --> HTTP
  HTTP --> Identity["認証・所属・契約・失効確認"]
  Identity --> Registry["公開判定と実行時認可"]
  Registry --> P["ProMarker の資産認可と業務処理"]
  Registry --> Other["別アプリの提供ツール"]
  Identity --> Audit["監査・負荷計測"]
  Registry --> Audit
```

## 判断と理由

| 論点 | 採用案 | 確認方法 |
| --- | --- | --- |
| 提供単位 | mirel の同一プロセス内に共通窓口を置く。アプリごとの専用サーバー増設を避ける | 別アプリのテスト用ツールを登録し、基盤の分岐追加なしで動かす |
| 通信 | Streamable HTTP の単一 URL。最初はステートレスな JSON 応答。GET 通知は提供しない | 実クライアントの初期化、一覧、実行、GET 405、未知の版の扱い |
| アプリ接続 | 既存の業務サービスと明示的なアダプターを使う。REST コントローラや Mira の内部ツールを自動公開しない | 登録のない名前、重複、権限不足、停止後の直接実行を拒否 |
| 認可 | 一覧の表示条件と実行権限を区別し、呼出しごとに再判定する | 一覧取得後の剥奪を含む否定試験。非表示ツールの存在をエラーで明かさない |
| 来歴 | 許可したメタデータだけ監査に流す | 引数、出力本文、トークン、未知のツール名、例外本文が記録されないことを試験する |

### 通信と互換性

初回は対象クライアントが対応する [2025-11-25 版](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports) を実証する。initialize、notifications/initialized、ping、tools/list、tools/call が対象。セッション ID を認証に使わない。通知用 GET を提供しない場合は 405 を返す。Origin がある場合は許可リストと照合する。

[2026-07-28 版](https://modelcontextprotocol.io/specification/2026-07-28/basic/transports/streamable-http) は GET ストリームとプロトコルセッションを廃止し、リクエストのメタデータ契約も異なる。版名だけを追加しない。接続先と SDK の対応表を維持し、版ごとの試験を通した後に追加する。長時間の生成、進捗通知、再開は別途設計する。

### 本番公開までに必要な認証・認可

- [OAuth 保護リソース](https://modelcontextprotocol.io/specification/2025-11-25/basic/authorization) として公開 URI を固定する。発行元、署名、対象リソース、有効期間、失効、クライアントを検証し、保護リソースのメタデータを公開する。既存の Web ログインで利用する OAuth クライアントと、MCP 用の認可サーバーを区別する。認可サーバー選定と非対話 CLI の発行手順は未決定。
- WebSecurityConfig のゲスト時の全許可に依存せず、専用の SecurityFilterChain を既存経路より優先する。Cookie、ゲスト、別用途のトークンを拒否し、認証に失敗した要求はツールに届かせない。下流へのトークン転送を禁止する。
- 主体とクライアント、テナントは検証済みの認証情報に結び付ける。引数や任意のヘッダーで上書きさせない。現在の所属・契約・権限と委任スコープの共通部分だけを許可する。所属や公開設定を再取得できないときは拒否する。
- 実行時は対象資産の所属もアプリで照合する。既存の TenantContext は ThreadLocal なので、実行区間を限定し例外時も元に戻す。非同期境界には検証済みの主体を明示的に渡す。キャッシュを共有する場合は主体・テナント・権限変更を考慮する。

### 認可サーバーの実証範囲

Spring Authorization Server は実行用 JAR に含める。MCP を有効にした発行元は複数テナントで一つの MCP リソースを扱う。

1. 未認証の POST に 401 と `WWW-Authenticate` を返す。クライアントは [RFC 9728](https://www.rfc-editor.org/rfc/rfc9728) のメタデータ、認可サーバーのメタデータの順で取得する。リソースと発行元の URL は設定値に固定する。
2. 管理側で登録した公開クライアントに Authorization Code と PKCE S256 を要求する。ログイン後に利用者が promarker:read に同意する。認可要求とコード交換の両方で resource が登録値と一致することを確認する。
3. 有効期間 5 分の署名付き JWT を発行する。aud は対象リソースのみ、jti は委任 ID。更新トークンは発行しない。リクエストごとに委任、主体、テナント、登録クライアント、スコープ、現在の所属を確認する。
4. 所有者が選択した委任を削除すると次の要求から 401 になる。同じ利用者・テナント・クライアントの記憶済み同意も同一トランザクションで解除する。他の発行済み委任は個別に扱う。これは内部操作であり、RFC 7009 の HTTP 失効 API は試験対象外。

### mirel ログインとテナントの境界

[認可画面用の本人確認](../../../backend/src/main/java/jp/vemi/mirel/foundation/mcp/McpIdentity.java) は mirel の JwtService で Web ログイン用 JWT を検証する。CLI 用 JWT は拒否する。画面で選択したテナントを明示的に渡し、X-Tenant-ID や既定テナントから補完しない。利用者・システムアカウントの有効性、ロック、テナントの ACTIVE 状態、現在の所属を確認する。所属ロールは MEMBER、MANAGER、OWNER に限定する。

認可用の主体名は `利用者ID@テナントID` とする。各 ID は英数字と `_.-` の 1〜36 文字に限定し、区切り文字の混入を拒否する。Web JWT はこの主体に保存しない。Spring の同意キーは登録クライアント ID と主体名の組で、テナントごとに分離される。コード交換では保存済み主体から sub と tenant_id を復元する。コード交換時・MCP 利用時にもアカウントと所属を再検査する。

- ループバック HTTP 試験では一時鍵とメモリ上の登録・委任を使う。
- [PostgreSQL 結合試験](../../../backend/src/test/java/jp/vemi/mirel/foundation/mcp/McpTenantGrantTest.java) では実際の JwtService と JPA、MockMvc、Spring Authorization Server の JDBC 実装を組み合わせる。同梱 SQL を PostgreSQL 用に変換し、登録・同意・委任を保存する。試験トランザクション内でリポジトリを作り直し、2 テナントの個別失効を検査してロールバックする。プロセス再起動をまたぐ検証は残る。
- 本番公開前に運用鍵の配布、専用 DB の移行、制限値とログ保管の運用設計が必要。動的登録とデバイス認可は対象外。

### ブラウザーでの同意と解除

[McpWeb](../../../backend/src/main/java/jp/vemi/mirel/foundation/mcp/McpWeb.java) は認可サーバー専用の SecurityFilterChain を構成する。既定では登録しない。結合試験では認可画面を優先順位 1、MCP サーブレットを 2 にして Web の API 認証を有効にして起動する。MCP_TEST_API_ENABLED=false でゲストモードも検証できる。フロントと発行元は同一オリジン、バックエンドのコンテキストパスは /mipla2 とする。MCP のツール呼び出し自体は引き続き Bearer のみを受け付ける。

1. `GET /oauth2/authorize` で登録済みクライアント、コールバック、resource、読み取りスコープ、PKCE を確認し、所属と利用資格を満たすテナントを表示する。利用者が選択して POST する。同意済みならコード発行に進む。
2. 初回は `GET /mcp/consent` で保存済み申請の state からクライアントとテナントを取得する。許可・拒否の POST では Cookie で再認証し、申請の主体・テナント・クライアントとの一致を確認する。拒否すると access_denied と元の state が返る。
3. `GET /mcp/connections` で利用資格のあるテナントごとに、同意または有効期限内の接続があるクライアントを表示する。解除の POST では対象利用者・テナント・クライアントの同意とすべての委任（保留中の申請を含む）を同一トランザクションで削除する。個別の委任を失効する内部操作とは範囲が異なる。

ブラウザーの POST には Spring のセッションに紐付いた CSRF トークンを要求する。認可サーバー標準の CSRF 除外があるため、ブラウザー経路で専用フィルターを先に通す。フォームの CSRF トークンと選択欄は認可要求の保存対象から除外する。トークン交換にはブラウザーの Cookie や CSRF トークンを要求しない。

MockMvc ではフォームの hidden 値とセッションを引き継ぎ、許可・拒否・解除、CSRF 欠落、別テナントへの差し替え、HTML エスケープを確認する。ブラウザーのフォーム送信には same-origin の Referrer-Policy を指定し、Origin がある場合は発行元と一致することを確認する。

### ログイン復帰と失効時の競合

- 未ログインの認可要求は登録値を確認した後にセッションに保存する。ログイン画面にはランダムな識別子だけを渡す。パスワードまたは OTP でログインした後、固定の `/mipla2/mcp/resume` から申請に戻る。有効期間は 5 分で、同じセッションの最新の申請だけを保持する。使用後の再アクセスは 410。接続管理への未ログインアクセスは 401。MCP の復帰経路では GitHub ログインを表示しない。
- Web のアクセス・更新 Cookie は発行と削除の両方で Secure、HttpOnly、SameSite=Lax、Path=/ に統一する。通常の HTTP ホストでは Cookie が送られないため開発環境も HTTPS を推奨する。cloud ではセッション Cookie にも Secure を設定する。
- Spring の JDBC 保存処理は行が存在しない場合に新規作成する。[McpJdbcGrants](../../../backend/src/main/java/jp/vemi/mirel/foundation/mcp/McpJdbcGrants.java) はトークン保存時に PostgreSQL の対象行をロックし、解除済みの行の再作成と使用済みコードでの二重発行を拒否する。競合試験は別スレッドでコードを読み、解除のコミット後に保存を再開して invalid_grant と行の不在を確認する。

### 読み取り専用の起動設定

[McpConfiguration](../../../backend/src/main/java/jp/vemi/mirel/foundation/mcp/McpConfiguration.java) は `MIREL_MCP_ENABLED=true` のときだけ有効になる。既定では MCP 用の OAuth エンドポイント、サーブレット、接続プール、定期削除を作らない。設定を変更したときは再起動する。本番の有効化前に隔離環境で以下を検証する。

1. 専用 PostgreSQL にスキーマ所有者で接続し、リポジトリルートから次を一度だけ実行する。空のスキーマを新設するための手順で、既存の同名スキーマがあれば失敗してロールバックする。既存スキーマを削除して再実行しない。

```sh
psql -X --single-transaction -v ON_ERROR_STOP=1 \
  -f backend/src/main/resources/mcp/bootstrap.sql \
  -f backend/src/main/resources/mcp/postgresql.sql
```

2. 実行ロールに mirel_mcp の USAGE、oauth2_registered_client の SELECT と INSERT、oauth2_authorization と oauth2_authorization_consent の SELECT、INSERT、UPDATE、DELETE、mcp_publication の SELECT を付与する。公開許可の編集には別の管理ロールを使う。
3. 下表の環境変数を配備先で設定する。起動時にクライアントを登録し、再起動時には同じ登録 ID を使用する。同時に有効なクライアントは 1 件。リダイレクト先を変える場合は新しい ID を採番し、旧 ID の同意を引き継がない。
4. 利用者とテナントの所属、対象資産の利用権、クライアントを管理者が確認し、明示的に許可した版のみ登録する。最後に Redis で受付を有効にする。停止時は Redis の受付を止め、全経路を閉じる場合は起動設定も無効にして再起動する。

| 環境変数 | 値 |
| --- | --- |
| MIREL_MCP_ISSUER | 例 `https://mirel.example.org/mipla2`。パスはサーブレットコンテキストと一致させる |
| MIREL_MCP_JWKS | 専用の秘密 JWK Set ファイルの絶対パス。秘密管理基盤から読み取り専用でマウントし、Web 公開領域に置かない。各ノードの再起動で再読込 |
| MIREL_MCP_DB_URL、MIREL_MCP_DB_USER、MIREL_MCP_DB_PASSWORD | 専用の PostgreSQL JDBC URL、ロール、秘密管理基盤からのパスワード。別ホストへの接続では証明書を検証する |
| MIREL_MCP_CLIENT_ID、MIREL_MCP_CLIENT_REDIRECT | 登録する公開クライアントの ID と完全一致の HTTPS コールバック。ローカル CLI はループバック IP への HTTP も可 |
| MIREL_MCP_NAMESPACE | Redis 用の環境固有名。英数字、ハイフン、アンダースコアの 1〜64 文字 |
| MIREL_MCP_LIMIT_PEER、MIREL_MCP_LIMIT_TENANT、MIREL_MCP_LIMIT_SUBJECT、MIREL_MCP_LIMIT_CLIENT | 任意。60 秒あたりの初期上限は順に 60、30、15、10 |

#### ProMarker の公開許可

既存の mste_stencil はテナントや所有者を持たない。[PublishedStencils](../../../backend/src/main/java/jp/vemi/mirel/apps/mste/mcp/PublishedStencils.java) は本人の所属確認に加えて専用テーブルを呼び出しごとに参照する。公開許可は Web 側の権限と自動同期しない。資産の利用権を変更する前に該当の許可を削除する。以下は psql 変数に確認済みの値を設定した場合の例。sha256 は承認した stencil-settings.yml のバイト列から求めた小文字の 16 進数。

```sql
insert into mirel_mcp.mcp_publication
    (tenant_id, subject_id, client_id, stencil_id, serial, stencil_name, settings_sha256)
values (:'tenant', :'subject', :'client', :'id', :'serial', :'name', :'sha256');
```

検索は許可された候補の先頭 50 件を ID と版の順に検証する。ProMarker の解決順で見つかった定義が 64 KiB 以内で、ハッシュ・ID・版・名称が一致したものだけを返す。詳細取得は入力 ID、名前、型、必須指定に限定する。初期値やファイルの内容は返さない。許可が 0 件の場合はツール一覧が空になる。生成・更新操作は提供しない。

### 公開前の運用手順

**署名鍵**　[McpSigningKeys](../../../backend/src/main/java/jp/vemi/mirel/foundation/mcp/McpSigningKeys.java) には専用の RSA 鍵セットを渡す。署名用秘密鍵は 1 本、検証には旧公開鍵も使える。鍵ごとに異なる kid を割り当て、RS256、2048 ビット以上に限定する。切替時は新公開鍵を全ノードへ先に配布し、新秘密鍵と旧公開鍵の組に replace する。旧鍵の最終発行から 5 分と時計差の余裕を置いて旧公開鍵を外す。漏えい時は即時に外す。更新前に鍵ペアの署名と検証を行い、失敗時は現行セットを保持する。運用鍵の調達、配布、複数ノードでの切替は配備環境で確認する。

**認可情報**　専用 PostgreSQL スキーマに Spring Authorization Server の登録、委任、同意の各テーブルを作成する。blob は text、timestamp は timestamptz に変更し、[追加 DDL](../../../backend/src/main/resources/mcp/postgresql.sql) を適用する。既存の平文データは持ち込まず再認可する。認可コードとアクセストークンは SHA-256 の照合値を保存する。state、利用者、テナント、認可メタデータは残るため、DB とバックアップの暗号化・権限分離・ログ除外も行う。同意待ちの申請は 5 分で無効になる。有効化した各ノードは起動から一定時間後に最大 500 件を削除し、処理終了後に同じ間隔で繰り返す。MIREL_MCP_CLEANUP_SECONDS の既定値は 60 秒で、1〜3600 秒を指定できる。継続中の同意は削除しない。

**停止と制限**　[McpRateLimit](../../../backend/src/main/java/jp/vemi/mirel/foundation/mcp/McpRateLimit.java) の Redis 名前空間は環境ごとに分ける。全インスタンスで共有する `mcp:<namespace>:status` が `enabled` の間だけ新規 POST を受け付ける。キーの削除または Redis 障害で 503 になる。実行中の操作は中断しない。接続元、テナント、テナント内の利用者とクライアントの順に固定時間窓で制限し、超過時は 429 と Retry-After を返す。各カウンターは独立して増加する。転送設定は信頼できるプロキシに限定し、接続元が全員同じにならないことを確認する。

**監査**　認証失敗は MCP_AUTH_FAILED に記録し、入力や未検証の利用者情報を残さない。ツール一覧と実行は同じ要求 ID で開始と結果を記録する。開始を書けない場合はツールを実行せず、完了を書けない場合は結果を返さない。実行済みの副作用は取り消せないため、生成の公開前に障害復旧と冪等性を検証する。

**HTTPS**　同一オリジンで /mipla2 を転送し、以下の経路をフロントエンドの画面より優先する。結合試験は一時証明書の公開鍵を指定し、転送ヘッダーを変えても公開 URL が固定されることを確認する。実配備先の証明書チェーンとプロキシ設定は別途検証する。

| 外部 GET | バックエンド |
| --- | --- |
| `/.well-known/oauth-protected-resource/mipla2/mcp` | `/mipla2/.well-known/oauth-protected-resource/mipla2/mcp` |
| `/.well-known/oauth-authorization-server/mipla2` | `/mipla2/.well-known/oauth-authorization-server` |


### 登録と ProMarker の移行

ツール名はアプリ名を接頭辞に付ける。入力制約とスキーマを同じ定義から扱う。最初は文字列引数とオブジェクト結果に限定する。未知の項目は拒否する。公開グループや利用者の表示設定で権限を増やさない。実行時の業務エラーは isError と安全なメッセージ、未知のメソッドや不正な引数は JSON-RPC エラーとして返す。

| 順序 | ツール | 境界と合格条件 |
| --- | --- | --- |
| 1 | promarker_search / promarker_describe | promarker:read。明示した同梱版だけを公開し、指定した版を固定する。ユーザー定義と組織定義は所属・公開範囲を証明できるまで除外 |
| 2 | promarker_validate | 入力検査を生成と共用し、ファイル ID の所有者とテナントを検証する。成果物は作らない |
| 3 | promarker_generate | 生成専用の権限、冪等性、件数・サイズ制限を追加。短命の成果物参照を返す。取得時も利用者・テナント・有効期限を検査 |
| 4 | CLI / stdio | 共通窓口に接続する。既存の CLI の JSON と終了コードを変換・比較する。ZIP の差分確認、承認、適用は端末側に残す |

MIREL#3485 の専用版は比較用に保持する。入力検査と互換テストを段階的に移し、専用の REST 呼び出しを本番の別経路として維持しない。Web からの従来の生成は継続する。

### 運用と停止

- 監査にはサーバー発行の要求 ID、主体、クライアント、テナント、既知のツール名、判定、所要時間を残す。既存の mir_audit_log の項目・保持期間・閲覧権限と照合し、認証失敗は別途入口で記録する。共通アクセスログも本文・トークンを除外する。
- 認証前は接続元、認証後はテナント・主体・クライアント別に制限する。既存の RateLimitService には Redis 障害時に許可する分岐がある。MCP では上限判定不能時に停止する。429、Retry-After、サイズ超過、処理時間、並列数、監査障害の試験を本番公開条件に含める。
- 共通窓口とアプリ単位に停止手段を設ける。まず新規呼出しを止め、必要に応じて委任を失効し、既存 Web 経路が維持されることを確認する。再開前に拒否試験を再実行する。生成中ジョブの停止・再試行は書き込み公開前に決定する。

## 判定

初回実証の合格と本番公開は別に管理する。発行・失効、テナント別の実データ、監査の永続化、負荷・停止試験、各ホストとの互換性が揃うまで既定アプリに /mcp を登録しない。

## 読み取り実証の再現手順

既定ではサーブレットを登録しない。HTTP 結合試験が 127.0.0.1 の空きポートに Tomcat を起動し、終了時に停止する。公開アプリや実運用の認可サーバーには接続しない。

| 実装・試験 | 観測できること | まだ保証しないこと |
| --- | --- | --- |
| [McpGateway](../../../backend/src/main/java/jp/vemi/mirel/foundation/mcp/McpGateway.java) | 重複登録拒否、権限剥奪、引数制限、スレッド上のテナントの復元、監査項目の限定 | 組織カタログ、非同期処理、権限キャッシュ |
| [McpServlet](../../../backend/src/main/java/jp/vemi/mirel/foundation/mcp/McpServlet.java) | Java SDK 1.1.5 のステートレス HTTP、Origin・版・認証・受付制限、固定長 64 KiB までの JSON | 実配備先での公開、チャンク転送、SSE、本番負荷での制限値 |
| [McpTokenVerifier](../../../backend/src/main/java/jp/vemi/mirel/foundation/mcp/McpTokenVerifier.java) | 署名付きテスト JWT、発行元、単一の対象 URI、期限、主体、クライアント、テナント所属、退会・ゲストの拒否 | 運用鍵の更新、実ユーザーの所属変更と同意の連動 |
| [McpPersistenceTest](../../../backend/src/test/java/jp/vemi/mirel/foundation/mcp/McpPersistenceTest.java) | PostgreSQL の所属を照会し、ツール成功・拒否を mir_audit_log に保存して再読込。試験後はロールバック | 独立トランザクション、ログ保管・削除の運用 |
| [ProMarkerReadTools](../../../backend/src/main/java/jp/vemi/mirel/apps/mste/mcp/ProMarkerReadTools.java) | 同梱の Hello World、Python Domain Boundary、Spring Boot Service の ID・版・入力 | 上書きレイヤー、親設定、組織ごとの公開資産、生成 |
| [Python SDK と CLI の照合](../../../tools/mcp/check_read_tools.py) | 同じ HTTP 窓口に接続し、検索結果、指定版の入力、不明な版の失敗を照合 | 各製品のホスト設定 |

### SDK、CLI と認可のテスト

[OAuth 結合試験](../../../tools/mcp/check_oauth.py) は Python SDK の OAuthClientProvider とテスト用のログイン・同意処理を使う。コールバックはリダイレクト先からコードと state を受け取り、端末のポートで待ち受けない。CLI 自体は引き続き発行済みトークンを受け取る。

JDK 21 と Python 3.13 を使い、リポジトリルートから実行する。SDK 試験を実行するには MCP_TEST_PYTHON を仮想環境内の Python の絶対パスにする。未指定時は Python の結合試験をスキップする。環境変数だけを変えたときも Gradle のキャッシュを使わないようにする。

```bash
python3.13 -m venv /path/to/mcp-venv
/path/to/mcp-venv/bin/python -m pip install -r tools/mcp/requirements.txt
export MCP_TEST_PYTHON=/path/to/mcp-venv/bin/python
sh gradlew --max-workers=2 :backend:test --rerun --tests 'jp.vemi.mirel.foundation.mcp.*'
```

### PostgreSQL と監査のテスト

**e2e プロファイルは create-drop を使用する。必ず使い捨ての検証専用データベースを指定する。** DATABASE_URL、DATABASE_USER、DATABASE_PASS に専用接続情報を設定してから、上記コマンドに MCP_TEST_DATABASE=disposable を付ける。接続先を確認するまで有効にしない。この指定がないと DB 試験をスキップする。

### 実ブラウザー試験

[ブラウザー試験](../../../tools/mcp/check_browser.cjs) は既存フロントの Vite、Playwright、Edge、OpenSSL を使う。ワークスペースの依存をインストールし、既存 e2e 起動時の mir_mira_vector_store テーブルを用意した上記の使い捨て PostgreSQL に加えて専用 Redis を起動する。REDIS_HOST と REDIS_PORT を設定し、MCP_TEST_NODE に Node の絶対パスを指定する。MCP_TEST_DATABASE=disposable と併用し、Gradle の対象を `jp.vemi.mirel.foundation.mcp.McpBrowserTest` にする。テスト専用のランダムな利用者を作り、コールバックをブラウザー内で捕捉する。パスワード経由で許可・検索・解除し、別のブラウザーコンテキストで OTP を検証して再同意を拒否する。メール配送はテスト用の代替実装で受け取り、外部に送信しない。両モードで Cookie だけの検索と解除後の検索は 401、正しいトークンでのみ一時ストレージの許可済みステンシルの検索と詳細取得が成功する。試験ごとに mirel_mcp スキーマが存在しない新規 DB を使う。運用中の DB、Redis、認可サーバーには接続しない。

### CLI 契約

[読み取り CLI](../../../tools/mcp/mirel.py) は標準入力の JSON オブジェクトを受け、search を promarker_search、describe を promarker_describe に変換する。接続先は MIREL_MCP_URL、Bearer は MIREL_MCP_TOKEN に設定し、秘密値をコマンド引数に含めない。接続先は HTTPS、ループバックのみ HTTP も許可する。

- search の入力例は `{"query":"boundary"}`。結果は data.stencils の id、name、serial。
- describe の入力例は `{"id":"/samples/python-boundary","serial":"261218A"}`。結果は data.inputs。
- 成功は終了コード 0。ツール拒否・業務エラーは 1、設定と入力形式は 2、識別できた HTTP 401・403 は 3、通信・その他の失敗は 4。現時点で #3485 と完全互換ではない。検索対象、フィールド名、エラーの対応表を移行前に確定する。
