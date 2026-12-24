# ProMarker 生成ZIPの差分確認と適用

MIREL#3477 のローカルツール。macOS / Linux、Python 3.9 以降の標準ライブラリで動作する。ProMarker の生成ZIPを展開せずに読み、対象ディレクトリと比較する。Webからのダウンロード後に利用できる。

## 手順

信頼できるステンシルの版ディレクトリ、生成時の入力JSON、ダウンロードしたZIPを用意する。次は MIREL#3479 のサンプルで、ツールと同じディレクトリから Bash で実行する例。対象のパスは実際の作業場所に合わせる。

```bash
mkdir -p sandbox
python3 -I workspace.py digest example/261218B
args=(example/generated.zip --root sandbox --id /workspace/python --serial 261218B
      --inputs example/inputs.json --source example/261218B
      --digest 2f9f7ddc9ec0743a6028ec4dac889a313104801f5026e743b57f73908f6c172c)
python3 -I workspace.py plan "${args[@]}"
```

各ファイルの action と diff を確認する。特にワークフロー・スクリプト・エージェント向け指示は実行前に内容を確認する。承認した計画の plan_sha256 を次のコマンドに渡す。

```bash
python3 -I workspace.py apply "${args[@]}" --approve '確認したplan_sha256'
python3 -I workspace.py verify "${args[@]}"
```

- plan は書き込まない。create は新規、unchanged は同一、conflict は内容または種類が異なる既存パスを表す。競合時は全件を止める。初回適用済みの出力を更新するには下記の upgrade を使う。履歴と旧ZIPがなければ別の空ディレクトリで確認する。
- apply は対象ルートの識別情報、ZIP、入力、ステンシル情報と各出力先の内容から計画を再計算する。承認値の不一致で停止する。新規ファイルだけを排他的に作成し、全件を読み戻した後に .promarker/history/ にJSONを記録する。既存ファイルの強制上書き機能はない。
- verify は現在のファイルと指定したZIPを比較する。業務ロジック変更後の規則検査は別途、サンプルのルートで `python3 -I tools/check_boundary.py` を実行する。
- 標準出力はJSON。終了コードは 0 が成功、1 が競合・未承認・計画不一致・検証不一致、2 が引数・形式・入出力エラー。引数構文エラーは標準エラーに表示する。

## 記録と制約

- 履歴には日時、適用先、ID、serial、ステンシルと入力とZIPのSHA-256、出力別の前後ハッシュと検証結果を残す。入力値と差分は保存しない。plan と verify の差分には秘密情報が含まれ得るため共有に注意する。ローカルの履歴には絶対パスが入る。
- digest は版ディレクトリ内の相対パスと各ファイルの SHA-256 をキー順にJSON化してハッシュする。親設定など版外の資産は含まない。--source を指定すると再計算する。省略時は申告値を記録し source_checked=false とする。ID・版・入力とZIPの対応は呼び出し元が保証する。承認値は変更検出用であり署名機能はない。
- ZIPは共通の外側ディレクトリ1個、512エントリまで。ZIP、展開後の総量、既存ファイル合計はそれぞれ32 MiBまで。リンク、階層外参照、.git、.promarker、大小文字等の衝突を拒否する。バイナリ、前後計64 KiB超または4,000行超の差分は null。ハッシュと原本を確認する。
- 通常の書き込み失敗時は新規ファイルを取り消す。空ディレクトリが残る場合がある。強制終了や並行変更をまたぐ原子性は保証しない。適用中は他のプロセスによる編集を止める。生成されたコードは自動実行しない。
- ツールの全テストは `python3 -B -m unittest discover -v` で実行する。Nyask納品ZIPには example/ と一時ディレクトリでサンプルを検証する check_example.py も同梱している。

## プロジェクトの初期化

リポジトリ直下を対象に、利用側は consumer、管理側は author、両方は both を指定する。Python 標準ライブラリだけで動き、接続や生成は行わない。

```sh
python3 -I tools/promarker-workspace/workspace.py init --root . --mode both
python3 -I tools/promarker-workspace/workspace.py init --root . --mode both --approve "$REVIEWED_PLAN"
```

初回は計画を確認し、適用時は同じ引数に計画の plan_sha256 を指定する。consumer は空の .promarker/project.json と説明、author は .promarker/ 内に AGENTS.md、README.md、workflow.md、rules/、patterns/、stencils/、tests/ を準備する。既存のルート指示書を変更しない。雛形どおりなら unchanged、独自の内容なら preserve として保持する。差分は新規作成するものだけを表示する。再実行で不足分を補える。

両モードで .promarker/.gitignore がなければローカル履歴と試行結果などを除外する設定を作る。既存設定は変更しないので、独自の除外規則を使う場合は history/ と runs/ が追跡されないことを確認する。プロファイルの記入方法は[CLIの利用手順](../../docs/promarker/04_CLI_MCP.md)、管理者の試行は[管理者用ツール](../promarker-authoring/README.md)を参照。

## 版の更新と一回分の取消

初回 apply の receipt（対象ルートから見た .promarker/history/ 以下の相対パス）と、そのとき使った ZIP を保持する。履歴には生成した本文を残さないため、旧 ZIP はプロジェクトの外に保管しておく。初回適用時の履歴も利用できる。対象は適用したチェックアウトに限定する。

1. [配布状態](../../docs/promarker/04_CLI_MCP.md) を確認する。切替先を人が決め、公開版をプレビューして新版 ZIP を生成する。廃止された場合にローカルコードを自動削除する処理はない。
2. 以下の Bash の例で計画を確認する。NEW_INPUTS は今回の入力 JSON、NEW_DIGEST は版の SHA-256。旧版と同じ ID を指定する。同一 serial で入力だけを変更した再生成にも使える。原本を持つ場合は --source も指定できる。
3. 承認した場合だけ同じ引数で --approve を追加する。適用後は出力された receipt を次回の起点にする。プロファイルは自動変更しない。利用設定の版と指紋を更新する際は別途差分をレビューする。

```bash
tool=(python3 -I tools/promarker-workspace/workspace.py)
args=("$NEW_ZIP" --previous "$OLD_ZIP" --receipt "$RECEIPT" --root .
      --id "$ID" --serial "$NEW_SERIAL" --digest "$NEW_DIGEST" --inputs "$NEW_INPUTS")
"${tool[@]}" upgrade "${args[@]}"
"${tool[@]}" upgrade "${args[@]}" --approve "$REVIEWED_PLAN"
```

| action | 判断と適用内容 |
|---|---|
| create | 新版だけにある未使用パスを作成 |
| replace / remove | 前回ツールが作成し、現在も前回の出力と同じファイルだけを変更または削除 |
| unchanged | 変更なし |
| keep_local | 生成側に変更がないので、現行の手修正や手動削除を維持 |
| already_applied | 既に新版と同じ状態。今回の書き込みも取消も行わない |
| conflict | 手修正との競合、既存ファイルの所有者が不明、パスの種類の変更など。全件停止 |

local_diff は前回出力から現行ファイルへの差分、generated_diff は前回出力から新版出力への差分。ファイル単位で比較し、自動マージは行わない。入力・ZIP・履歴・ファイル状態が確認後に変わると計画は無効になる。手修正を残した場合、通常の verify は新版 ZIP との差を引き続き報告する。

### 直前の更新を取り消す

更新に使った2個の ZIP は同じ順番で指定し、UPDATE_RECEIPT に upgrade が返した新しい receipt を渡す。取消も計画と承認に分かれる。

```bash
reverse=("$NEW_ZIP" --previous "$OLD_ZIP" --receipt "$UPDATE_RECEIPT" --root .)
"${tool[@]}" undo "${reverse[@]}"
"${tool[@]}" undo "${reverse[@]}" --approve "$REVIEWED_UNDO"
```

更新で実際に変更したパスだけを戻す。更新後にそのパスが編集されていれば停止する。取消も履歴として追記し、旧版に戻した状態から再度 upgrade できる。過去の計画の再使用や、同じ履歴からの分岐は拒否する。

### 保護範囲

- 旧 ZIP はバイト列と各ファイルの指紋を履歴と照合する。新版は初回適用と同様に生成元の確認が必要。信頼できない履歴を流用しない。入力値、生成本文、差分は履歴に保存しない。
- ハードリンク、特殊な権限、リンク経由のパス、大小文字だけの改名などは停止する。通常の実行権限は維持する。所有者・ACL・拡張属性・更新時刻の復元は対象外。
- 適用中は他の編集を止める。書き込み失敗時は元のファイルを戻す。強制終了時、同時編集時、復旧そのものの失敗時は残った .promarker-backup- で始まるファイルを確認する。空のディレクトリが残ることがある。
