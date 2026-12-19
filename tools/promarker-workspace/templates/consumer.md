# 公開版の利用設定

project.json の profiles に名前を付け、公開済みの id、serial、stencilSha256 と共有可能な既定値 inputs を登録する。接続先や認証情報は含めない。更新時は旧版を生成した ZIP と history/ の適用記録を用意し、新版の差分を確認する。履歴や ZIP はコミットしない。
