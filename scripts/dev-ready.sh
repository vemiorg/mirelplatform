#!/usr/bin/env bash
# Run only after the development services are ready. Never print credentials.
set -eu
cat <<'HELP'
開発用サンプルDBの場合は /login →「パスワードでログイン」→ ユーザー名 admin。
初期パスワードは packages/e2e/tests/specs/studio_seeded_data.spec.ts の loginPage.login 第2引数を参照。
既存DBで変更済みのパスワードは初期値に戻りません。
HELP

[[ ${1:-} == --cloud ]] || exit 0
if [[ ! -r /run/codex-ssh/host_key.pub ]]; then
  echo 'SSH のホスト鍵を確認できません。Cloud の SSH 設定を確認してください。'
  exit 0
fi
cat <<'HELP'
HTTP Preview が開けない場合は Mac のターミナルで公式 SSH 転送を使用します。
Cloud の environment_status から毎回 environment_id と SSH (22) を確認してください。
接続前に下記の鍵指紋を照合し、不一致なら接続を中止してください。
HELP
ssh-keygen -lf /run/codex-ssh/host_key.pub -E sha256
cat <<'HELP'
ENV_ID='ここを今回のenvironment_idに置換'
HELP
printf "ssh -NT -o ExitOnForwardFailure=yes -o 'ProxyCommand=codex tcp-tunnel --environment-id %%n' -L 127.0.0.1:15173:127.0.0.1:5173 %s@\"\$ENV_ID\"\n" "$(id -un)"
echo 'Mac で http://127.0.0.1:15173/login を開きます。終了は Ctrl+C。'
