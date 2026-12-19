# ProMarker 未登録版の試行

アプリ固有の原本は対象プロジェクト内、共通原本は専用リポジトリで管理できる。どちらも [試行クライアント](starter/README.md) に対象の版ディレクトリと合成入力を明示する。生成処理はサーバーに限定する。通常の MCP では引き続き利用権限のある公開版だけを生成できる。

[管理者向けMCPの設定と申請手順](ADMIN_MCP.md)

## 管理者用 API

POST `/mipla2/apps/mste/authoring/preview` にアプリ管理者の Bearer と JSON を送る。通常の MCP トークンは使わない。サーバーで管理者ロールを検査する。既定ではルートを登録しない。

- 送信内容は files（相対パスから Base64 へのマップ）、stencilSha256（版全体の指紋）、inputs（合成入力）。stencil-settings.yml と files/ 以下の UTF-8 の FTL に加え、構造化版は schema.json を含める。公開版と同じスキーマ・制約・参照整合性・Excelマッピングで検証する。単純入力と構造化契約の混在、一般のファイル入力、パスワード、親版の解決は対象外。
- 任意の workbook は mapping、selector、sha256、content（合成 XLSX 全体の Base64）。原本の上限は 8 MiB。宣言に upload が許可されたマッピングだけを試行できる。公開版向けの uploadId、管理済み台帳や認可済みデータへの参照は受け付けない。
- HTTP 本文は最大 14 MiB。ソースは計 1 MiB、設定とスキーマは各 64 KiB、最大 128 ファイル。出力は計 1 MiB。1プロセスあたり同時試行は2件。上流でもボディサイズ・接続時間・リクエスト頻度を制限する。
- data は mode=draft、id、serial、stencilSha256、requestSha256、files（出力パスと SHA-256）、outputs（パスからテキストへのマップ）。serial は入力値を返す。採番・公開・承認・DB保存は行わない。応答は no-store を指定し、本文や認証情報をログに出さないようプロキシ側も構成する。
- 413 はサイズ超過、422 は定義・入力・展開エラー、429 は同時数超過、503 は実行不可、504 は親プロセスの待機時間超過。拒否時はアプリ内で実行し直さない。

## サーバー運用者向け

この実装の試行先は Linux の専用検証環境。バックエンドは非特権ユーザーで起動し、そのユーザーが rootless Podman（/usr/bin/podman、リソース制限に対応した cgroup v2）を使えるようにする。端末や通常の SaaS イメージへの Podman 導入は不要。Podman が使えないコンテナ基盤ではこの機能を無効のままにする。別基盤向けのワーカー起動経路は未実装。

リポジトリルートでサーバー側の実行イメージを用意する。信頼したリビジョンからビルドし、運用者以外にイメージの更新を許可しない。

```sh
./gradlew :backend:draftWorker
podman build -f tools/promarker-authoring/Containerfile -t localhost/promarker-draft:1 backend/build/draft-worker
```

検証環境で通信遮断、読み取り専用、ホストのマウントや機密情報の受け渡しがないこと、時間・メモリ制限と終了時の破棄を確認する。試行を許可する環境だけ PROMARKER_AUTHORING_ENABLED=true を設定して再起動する。管理者と一般ユーザーで拒否・許可を確認してから利用する。テンプレートはコードとして扱う。生成結果も未承認なので実行前にレビューする。[FreeMarker の注意事項](https://freemarker.apache.org/docs/app_faq.html#faq_template_uploading)と [Podman run](https://docs.podman.io/en/latest/markdown/podman-run.1.html) を参照。

## 開発時の確認

```sh
python3 -IB tools/promarker-authoring/test_preview.py
./gradlew :backend:draftWorker :backend:test --tests '*DraftWorkerTest' --tests '*DraftParityTest' --tests '*DraftPreviewControllerTest' --tests '*StencilArchiveTest'
```

上記は CLI、ワーカー本体、認可・エラー処理、公開済み版との共通処理の試験。コントローラー試験では Podman 呼び出しを置き換える。サーバー実機での確認は別途必要。

## 公開前の回帰試験

[ProMarker verification](../../.github/workflows/promarker-verify.yml) は関連 PR と手動起動で実行する。実テナントや認証情報を必要としない。

- DraftParityTest は同じバイト列を一時 DB で公開前後に検証する。試行では登録も承認トークン発行も行わず、公開後の MCP プレビューと ZIP 内の各ファイルが試行内容と一致することを確認する。生成 Java は既存の ApiResponse に対して注釈処理を無効にしてコンパイルし、実行しない。
- check_worker.py は [定義表とメニュー](../promarker-contract/) を対象にする。入力例を版から分離し、[期待出力](expected/) との差分、再現性、合成 Excel との一致、不正セル・数式・参照切れの拒否をコンテナで検査する。期待出力を変更する PR では差分の理由を記載する。
- 独自のステンシルは個別に合成入力と期待出力を用意し、クライアントの --expected と --app を指定する。PR 中の未承認コードやステンシルを自動で本番サーバーへ送らない。公開操作はこの試験に含めない。

## 下書き登録

MCP 用 PostgreSQL の所有者が [drafts.sql](../../backend/src/main/resources/mcp/drafts.sql) を一度適用する。アプリ用の非所有者ロールには mirel_mcp.promarker_draft の SELECT・INSERT だけを許可する。MIREL_MCP_ENABLED と PROMARKER_AUTHORING_ENABLED に加え PROMARKER_AUTHORING_REGISTRATION=true のときだけ登録可能。管理者ロールと、X-Tenant-ID の有効な OWNER または MANAGER 所属をサーバーで確認する。

POST /mipla2/apps/mste/authoring/drafts に試行と同じバイト列を送る。ヘッダーは X-Tenant-ID、X-ProMarker-Source（組織/リポジトリ@完全SHA の申告値）、X-ProMarker-Serial（6桁と英大文字）、X-ProMarker-Request（本文のSHA-256）、X-ProMarker-Output（出力ファイルのパスとSHA-256を版と同じ方法でまとめた指紋）。毎回隔離ワーカーで再試行する。登録時の権限を再確認し、入力・出力・serial の不一致や既存版との競合は409、同一申請の再送は200と replayed=true を返す。申請者、日時、出所、版・要求・出力の指紋と原本だけを保存する。合成入力、Excel、生成物は保存しない。既存の公開許可に変更はない。

## 既存の SQL 管理経路での承認と配布

本節は従来の個人ログインによる手順。新しい [Web の版管理](../../docs/promarker/06_VERSION_MANAGEMENT.md) は後述の専用権限を使う。versions.sql 適用後は SQL からの公開・旧版復帰でもテナントの明示的な OFF 設定を必須とする。承認済みであっても ON または未設定の場合は公開できない。

MCP の generation.sql、drafts.sql の後に [catalog.sql](../../backend/src/main/resources/mcp/catalog.sql) を専用のスキーマ所有者で一つのトランザクションとして適用する。通常の MCP で配布版を使うには PROMARKER_AUTHORING_CATALOG=true を設定する。生成には従来通り MIREL_MCP_GENERATION と OAuth の生成権限が必要。既定では既存の公開許可だけを使用する。

1. 運用者がテナントと配布先（例 team:payments、org:development）ごとに promarker_audience に許可する subject_id、登録済み client_id、can_generate を設定する。所属の自動同期は行わない。異動時には許可を見直す。複数スコープではいずれかに生成許可があれば生成可能。同一ID・serialに既存の mcp_publication がある場合は既存許可を優先する。
2. promarker_reviewer に個人用の PostgreSQL ログイン名、実際の subject_id、can_approve と can_publish を登録する。申請者自身の承認は禁止。スキーマの CREATE は所有者に限定する。担当者には USAGE と promarker_review、promarker_decide の EXECUTE だけを付与する。アプリの実行ロールには promarker_visible と promarker_draft の SELECT、登録時のみ下書きの INSERT を許可する。レビュー担当のログインや権限をアプリ・AIと共有しない。
3. 担当者が個人ログインで原本をレビューし、出所コミットと全ファイル、テンプレートの安全性、検証した版の指紋、正常・異常系のCI結果を照合する。未確認・失敗時は承認しない。証跡にはCIの実行URLなど秘密を含まない参照を指定する。CIの成否は担当者が確認する。SQL関数は外部CIに接続しない。
4. 承認後、公開権限を持つ人が同じ版を指定して公開する。以下は psql の変数を使用する例。各決定を READ COMMITTED で実施する。試行用のアプリトークンでは実行できない。

```sql
select revision_sha256, request_sha256, output_sha256, source_ref, submitted_by,
       convert_from(source_files,'UTF8')::jsonb as base64_files
  from mirel_mcp.promarker_review(:'tenant', :'scope', :'id', :'serial');

-- 初回は現在の公開版がないため、第7引数を NULL とする。
select mirel_mcp.promarker_decide(:'tenant', :'scope', :'id', :'serial', :'pin',
                                 'approve', NULL, :'ci_run');
select mirel_mcp.promarker_decide(:'tenant', :'scope', :'id', :'serial', :'pin',
                                 'publish', NULL, :'ci_run');
```

更新時は第7引数に現在公開中の serial を渡す。別の担当者が先に変更した場合は拒否される。廃止は retire に現在版、旧版復帰は rollback に過去に公開した版の serial と pin を指定する。廃止後の復帰では第7引数を NULL にする。履歴は所有者が promarker_history の event_id 順に確認できる。登録、承認だけでは利用者に表示されない。旧版の利用者を自動更新せず、利用権のなくなった版へのリクエストは失敗する。原本をローカルディスクや既存のステンシルマスターに展開しない。

## 配布後の状態照会

カタログを有効にするときは catalog.sql 末尾の promarker_revision_state ビューも作り、MCP 実行ロールにこのビューの SELECT を許可する。既存の P1 環境には末尾の CREATE VIEW 文のみ追加する。ツール promarker_revision_status は promarker:read と現時点の対象テナント・利用者・クライアントの配布権限を確認し、過去に公開した ID・serial・指紋が一致したときだけスコープ内の現在の serial を返す。同じ版の既存個別許可が優先される場合は判定の対象から外す。

## Web の版管理・公開と公開カタログ

### データベース

1. 既存 MCP 用 PostgreSQL と Redis、認証、生成権限の設定を確認する。新規環境では [MCP 手順](../../docs/promarker/04_CLI_MCP.md) も参照する。所有者が bootstrap.sql、postgresql.sql、generation.sql、workbooks.sql、drafts.sql、catalog.sql までの適用状況を確認する。postgresql.sql は mirel_mcp を検索先にして適用する。適用済みの DDL は再実行しない。
2. 旧 Web からの直接保存を停止する。バックアップ後に所有者が [web-review.sql](../../backend/src/main/resources/mcp/web-review.sql)、[versions.sql](../../backend/src/main/resources/mcp/versions.sql) の順で、未適用分を一つのトランザクションで実行する。既存の公開履歴と提出原本を維持する。公開方針の初期行は作成されない。
3. MCP 実行ロールの既存権限に加え、作業版用の権限を設定する。担当者ごとに Web 専用の PostgreSQL ログインを作成する。MCP 実行ロール・スキーマ所有者・直接操作用の個人ログインは流用しない。以下のロール名、テナント、公開先、ユーザー ID は例。Web 担当者にテーブルへの直接権限、CREATE、promarker_decide の実行権限を付与しない。

```sql
grant select, insert, update, delete on mirel_mcp.promarker_work to mcp_runtime;
grant select, insert on mirel_mcp.promarker_draft to mcp_runtime;
grant select on mirel_mcp.promarker_web_visible, mirel_mcp.promarker_visible,
  mirel_mcp.promarker_revision_state to mcp_runtime;

grant usage on schema mirel_mcp to review_web_01;
grant select on mirel_mcp.promarker_queue, mirel_mcp.promarker_review_log,
  mirel_mcp.promarker_destinations to review_web_01;
grant execute on function mirel_mcp.promarker_review(text,text,text,text) to review_web_01;
-- 公開担当のログインだけに付与する
grant execute on function mirel_mcp.promarker_publish(text,text,text,text,text,text,text,bigint)
  to review_web_01;
insert into mirel_mcp.promarker_reviewer
  (tenant_id,scope_id,login_name,subject_id,can_approve,can_publish)
  values ('tenant','team:one','review_web_01','reviewer-user-id',false,true);
insert into mirel_mcp.promarker_web_audience (tenant_id,scope_id,subject_id,can_generate)
  values ('tenant','team:one','recipient-user-id',true);
```

Web 利用者の許可は promarker_web_audience、MCP 利用者の許可はクライアント別の promarker_audience で管理する。生成を許可しない場合は can_generate を false にする。両方で同じ公開履歴を参照する。複数の公開先で同じ版が配布されると、いずれかの生成許可が有効となる。担当解除時は担当行、専用ログインの権限、サーバー設定を見直す。

### アプリケーション

既存の mirel.mcp 設定と同じ DB を使用する。HTTPS を使用し、JDBC URL に認証情報を含めない。認証情報はサーバーのシークレット管理から供給する。原本、入力、出力、トークンをログに記録しない。担当者には ADMIN、対象テナントの有効な OWNER または MANAGER 所属、確認済みメールアドレスが必要。subject はログイン中のユーザー ID と一致させる。作業版のテスト・確定には上記の隔離ワーカーを使用する。

```yaml
mirel:
  mcp:
    enabled: true
    generation: true
promarker:
  authoring:
    enabled: true
    registration: true
    catalog: true
  web:
    catalog: true
  review:
    enabled: true
    accounts:
      - subject: reviewer-user-id
        login: review_web_01
        password: ${REVIEW_WEB_01_PASSWORD}
```

`promarker.review.legacy-approval` は既定で無効。移行中に旧確認コード API を使う場合に限り、旧承認権限とメール送信設定を確認して有効にする。旧 API で実行できる操作は承認のみ。Web の直接公開では使用しない。

### 公開方法を設定する

テナントの運用方針を確認し、承認経路を経ず公開担当者が直接反映してよいテナントに限り、所有者が次を実行する。この設定はテナント内の全公開先で有効になる。設定をアプリの実行ロールや Web 担当者から変更できるようにしない。

```sql
insert into mirel_mcp.promarker_policy (tenant_id,operation,workflow)
  values ('tenant','promarker.publish','OFF');
```

ON、未設定、方針の取得失敗時は新たな公開・旧版復帰を停止する。ON に切り替えても現時点では共通ワークフローは起動しない。公開の反映結果は [版管理・公開の操作ガイド](../../docs/promarker/06_VERSION_MANAGEMENT.md) に沿って各公開先で確認する。

### 公開までのブラウザ試験

`packages/e2e/tests/specs/promarker-v3/publication.spec.ts` は実際に公開履歴を書き込む。使い捨てのローカル環境でだけ、最初の担当先が `team:demo` のテスト用ユーザーに Web 公開と生成の権限を付与し、方針を OFF にする。上記機能と隔離ワーカーを起動し、PROMARKER_PUBLICATION_TEST=disposable と PROMARKER_E2E_USER、PROMARKER_E2E_PASSWORD を試験プロセスに渡す。Playwright の baseURL は localhost または 127.0.0.1 を指定する。試験後にテスト用 DB を破棄する。

## 公開先の利用権限を Web から管理する場合

所有者が versions.sql の後に [audience.sql](../../backend/src/main/resources/mcp/audience.sql) をトランザクションで一度適用する。既存の利用許可は維持され、管理権限の既定値は false となる。既存の Web 担当者全員に下記のビューの参照権限を設定し、利用権限を管理する担当者だけに関数の実行権限と対象の公開先を設定する。

```sql
grant select on mirel_mcp.promarker_managed, mirel_mcp.promarker_permissions,
  mirel_mcp.promarker_permissions_log to review_web_01;
grant execute on function mirel_mcp.promarker_set_access(text,text,text,text,text,text,text,bigint)
  to review_web_01;
update mirel_mcp.promarker_reviewer set manage_audience=true
where tenant_id='tenant' and scope_id='team:one' and login_name='review_web_01'
  and subject_id='reviewer-user-id';
```

サーバーで `promarker.review.access-enabled=true` を設定する。利用者の設定画面は既存の公開先で利用できる。公開先自体の新設、管理権限の委任・解除、公開方法の変更は所有者が行う。MCP の新規許可・変更はこのサーバーの mirel.mcp.client.id に限る。無効な所属や旧クライアントの許可は取り消しだけが可能。自分への付与・変更・取消はできない。Web 操作の履歴は promarker_access_event に記録する。所有者の直接 SQL による変更はこの履歴に含まれない。

複数利用者の E2E では、前節の使い捨て環境で最初の公開先 team:demo に /demo/order を公開し、担当者に管理を委任する。同一テナントの一般利用者 member と別テナントの一般利用者 visitor は利用許可なしで開始する。PROMARKER_TEST_MEMBER_PASSWORD と PROMARKER_TEST_VISITOR_PASSWORD をテストプロセスだけに渡す。公開先の確認、許可追加、生成への変更、別テナントの非表示、許可取消後の再生成拒否を確認する。
