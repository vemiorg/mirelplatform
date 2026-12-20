# 共通ワークフローの導入と受入確認（MIREL#3535）

## 最初の動作確認

Web ログイン後、「業務ワークフロー」から「フロー一覧」（`/workflow/process`）、「申請する」（`/workflow/apply`）、「受信箱」（`/workflow/tasks`）、「案件一覧」（`/workflow/audit`）に移動できる。既存のメニューを保持する環境では、必要に応じてメニュー管理で名称と「申請する」のリンクを更新する。

`/workflow` を直接開くと、テナントの OWNER・ADMIN・MANAGER は「フロー一覧」、MEMBER・USER は「受信箱」から始まる。システム全体の権限だけではテナントのフローを管理できない。ブラウザーでは `/mapi/workflow`、サーバーではコンテキストパス配下の `/workflow` を使用する。API は Web ログインの主体と `X-Tenant-ID` の在籍を照合する。

1. テナントの管理者が「新規作成」で「単独申請」を選び、フロー名を「社内規程の改定」とする。「承認のみ」を選び、最終承認者の候補を確認する。初期値は在籍者のいる役割を OWNER → ADMIN → MANAGER の順に選ぶ。自己承認は初期状態で禁止。
2. 「フォーム」で「変更理由」を必須、「影響範囲」を影響大の場合に必須として追加する。承認チェックの初期値は OFF。ON にした場合は「改定範囲を確認した」と入力する。下書きを保存し、一覧の最終編集時刻と「編集を再開」を確認する。
3. 「経路テスト」で申請者、申請時の所属、影響度を切り替える。選択した人の候補と除外理由、他の申請者で処理者が決まらない組み合わせを確認する。申請先が未確定のケースがあっても適用できる。実際の申請で必要な処理者が空ならその申請を止める。
4. 「この内容を適用」を押す。別の在籍者が「申請する」からフローを選ぶ。影響度を切り替え、入力の必須条件を確認して申請する。表示された案件番号と次の担当を控える。
5. 承認者が「受信箱」で開く。チェックが ON なら、未確認では承認できない。理由を入力すれば差戻し・否決できる。差戻し後は申請者が修正して再申請し、同じ案件の旧版・新版を確認する。単独申請では最終承認で完了する。

## 経路と証跡

- 各工程は自己確認、関係者確認、回覧、承認から選ぶ。回覧は配信後に進み、既読を別に記録する。承認と関係者確認は「いずれか1名」または「全員」。最終工程は影響度に依存しない承認とする。
- 処理者は本人、業務対象の作成者、グループ、テナントの役割、個人、主所属、申請時に選ぶ所属、指定組織から解決する。組織の階層は固定しない。組織指定時は役職で絞り込める。組織経由の承認者はその所属の `canApprove` が必要。ほかの経路での承認者は OWNER、ADMIN、MANAGER、または有効な所属で承認権限を持つ人とする。自己承認を許可しても権限条件は維持する。
- `mir_workflow` に下書き、適用版、操作との対応、グループ、経路プリセット、案件をテナント別に保存する。通常の JPA スキーマ更新で作成する。申請時のフロー版を保持し、再申請ごとに回答、対象、候補と除外理由を保存する。判断時に担当資格を再確認する。フローの編集や接続先の切替は新規申請から有効になる。
- 本人確認を有効にする場合は確認済みメール、Redis、メール送信設定が必要。8桁、5分有効、発行間隔1分。確認コードは主体・テナント・操作内容に結び付け、照合時に消費する。案件には保存しない。
- 案件は申請者、現在の担当者、回覧先、操作済みの参加者、テナント管理者が参照できる。業務側の原本差分を読むには別途そのアプリの参照権限が必要。

## ProMarker の接続

[版管理の導入手順](../../tools/promarker-authoring/README.md) を先に完了する。Web の版管理と同じ原本・公開先・公開履歴を使う。個人領域や組織に保存するだけでは申請されない。

1. MCP 側の PostgreSQL をバックアップし、`versions.sql` の後にスキーマ所有者が [workflow.sql](../../backend/src/main/resources/mcp/workflow.sql) を一度、単一トランザクションで適用する。既存ポリシーは変更されない。
2. Web レビュー、MCP、スキーマ所有者から独立した実行専用ログインを用意する。下記のロール名は例。テーブルへの直接書き込みは付与しない。管理画面から公開方法を変更する場合のみ最後の関数と委任行を設定する。

```sql
grant usage on schema mirel_mcp to workflow_delivery;
grant execute on function mirel_mcp.workflow_result(text,uuid,uuid) to workflow_delivery;
grant execute on function mirel_mcp.workflow_publish(text,uuid,uuid,text,text,text,text,text,text,text,bigint) to workflow_delivery;
grant execute on function mirel_mcp.workflow_policy(text,text,text,text) to workflow_delivery;
insert into mirel_mcp.workflow_policy_admin(tenant_id,subject_id) values ('<tenant>', '<user>');
```

3. `mirel.mcp.enabled`、`promarker.review.enabled` に加えて `promarker.workflow.enabled=true` を指定し、`promarker.workflow.login` と `promarker.workflow.password` は秘密情報の管理先から注入する。既存の `promarker.review.accounts` と公開先別の `can_publish` を使用する。接続を無効にしたままでも単独申請は利用できる。
4. 「フロー一覧」から申請元に「ProMarker ・ ステンシル公開」を選んで適用する。操作 ID は `promarker.publish`。続けて「ProMarker の公開方法」で現在の設定を確認する。「承認後に公開」を選ぶと ON、「権限者が直接公開」を選ぶと OFF。変更前後と主体は `workflow_policy_log` に残る。未完了案件がある間は画面から OFF へ切り替えられない。
5. ON では「版管理・公開」から確定版を選び「公開を申請」を押す。ステンシル ID、版、原本 SHA-256、公開先、現行版（初回は null）、最終イベント番号、テナントと申請者を固定する。未設定、未接続、検証失敗時に直接実行へ切り替えない。OFF のみ既存の直接公開を利用する。

版管理画面は ON の公開担当者に対して `GET /mapi/workflow/bindings/promarker.publish` で接続を照会する。ログイン中のユーザーと `X-Tenant-ID` の所属を確認し、操作が有効で、そのテナントに適用済みフローの対応がある場合に `{"connected":true}` を返す。未接続時は管理者にフローの適用を依頼する。照会失敗時は再確認できる。申請時の権限とフローの検証は引き続きサーバーで行う。

## 承認後の処理と復旧

最終承認の確定と同じトランザクションで実行 ID と READY を保存する。ワーカーは3秒間隔で最大20件を取り出し、行ロック下で RUNNING に変更する。ProMarker は申請者の権限と原本を再検証し、直接公開と同じ公開先・ステンシルのロックを取る。公開履歴と実行結果を同一トランザクションで記録する。

| 表示 | 操作 |
| --- | --- |
| 申請・承認の受付結果が不明 | 画面の「履歴を照会」で操作番号を照合する。成功が確認できるまで再送しない |
| 承認済み・業務処理中 | 案件を開くと結果を自動取得する。ワーカーが180秒以上応答しない場合は結果照会へ進む |
| 承認済み・結果照会待ち | 管理者が「実行結果を照会」を押す。実行 ID に対応する永続結果を確認する |
| 承認済み・業務処理失敗 | 原因を解消後、管理者が「業務処理だけを再試行」を押す。承認を繰り返さず同じ実行 ID を使う。対象の競合は再試行で上書きできない |
| 業務処理完了 | 案件履歴と ProMarker の公開履歴番号を照合する |

別アプリでは `WorkflowOperation` を Spring Bean として登録する。操作 ID は一意とする。`inspect` で権限と業務対象を検証し、表示名と担当者解決用の所有者を返す。`execute` はテナント、申請者、案件 ID、実行 ID、操作 ID、固定対象とフォーム回答を受け取り、再検証して冪等に処理する。`query` は業務データに保存した実行結果を返す。呼び出し元から `/workflow` に遷移するときの state は `{tenant, actor, operation, resource: {scope, id, serial, pin, active, event}}`。履歴番号は桁落ちを防ぐため文字列で渡す。

## DoD と対応テスト

MIREL#3535 の自己点検では下記の受入条件を 6 項目中 6 項目確認した。対象のバックエンド 18 件、フロントエンド 28 件がすべて成功し、PostgreSQL の公開制御テスト、型検査、ワークフローの ESLint、フロントエンドの本番ビルド、bootJar の生成も成功した。

| 受入条件 | テスト |
| --- | --- |
| 一覧から作成・再編集、版固定、テナント分離、未接続時の停止 | WorkflowPage.test.tsx、WorkflowIntegrationTest |
| 主所属と選択所属、候補なし、自己承認、影響度、全員判断、回覧 | WorkflowIntegrationTest |
| チェック初期 OFF、ON 時の全承認で必須、差戻し・再申請、本人確認 | WorkflowPage.test.tsx、WorkflowIntegrationTest、WorkflowBoundaryTest、approval.spec.ts |
| 操作中の抑止、確定後のフィードバック、回答維持、結果不明時の照会 | WorkflowPage.test.tsx |
| 競合時の二重進行防止、最終承認時だけ実行、失敗からの再試行 | WorkflowIntegrationTest |
| 権限喪失、専用ログイン、再配信、公開結果照会、直接公開の制御 | ProMarkerWorkflowTest、DraftReviewControllerTest、publication.sql |

```sh
./gradlew :backend:test --tests 'jp.vemi.mirel.foundation.workflow.*' --tests '*ProMarkerWorkflowTest' --tests '*DraftReviewControllerTest' --tests '*StencilArchiveTest'
cd apps/frontend-v3
pnpm exec vitest run src/features/workflow src/features/stencil-editor
pnpm exec tsc -p tsconfig.app.json
pnpm exec eslint src/features/workflow
pnpm exec vite build
```

PostgreSQL 結合テストは破棄可能な専用 DB でのみ `MCP_TEST_DATABASE=disposable` と `DATABASE_URL`（JDBC）、`DATABASE_USER`、`DATABASE_PASS` を設定して実行する。テスト用のスキーマとロールを作成・削除する。別途、同じ SQL 群を導入済みの空の検証 DB で `psql -v ON_ERROR_STOP=1 -f backend/src/test/resources/workflow/publication.sql` を実行する。テストデータはロールバックされる。

### ブラウザーでの受入確認

- 単独申請はテナント ADMIN と別の申請者で確認した。メニューから新規作成し、承認チェックを OFF から ON に変更した。保存・再編集・適用後、申請、未チェック時の承認抑止、差戻し、同じ案件への再申請、承認、再読込後の回答と履歴まで確認した。
- ProMarker 連携は隔離した DB で既存の版管理の権限条件を満たすテストアカウントを使用した。申請者にはシステム ADMIN とテナント OWNER を設定した。承認チェックは初期値の OFF とし、版管理から申請し、申請者と承認者のメール確認を別々に行った。最終承認後に自動公開され、案件と実行結果の ID が対応し、公開履歴が 1 件だけ作成された。公開後も申請時の差分を参照できた。

単独申請の再実行にはサンプルユーザーを含む破棄可能なローカル環境を使う。バックエンドを e2e プロファイルで起動し、フロントエンドの URL に合わせて次を実行する。フローと案件が生成されるため、共有環境には接続しない。

```sh
cd packages/e2e
WORKFLOW_TEST_DATABASE=disposable E2E_BASE_URL=http://127.0.0.1:5173 CI=true \
  pnpm exec playwright test tests/specs/workflow/approval.spec.ts --project=chromium --workers=1
```
