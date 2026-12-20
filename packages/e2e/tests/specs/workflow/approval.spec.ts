import { expect, test, type Page } from '@playwright/test';
import { LoginPage } from '../../pages/auth/login.page';

// Creates real flows and cases. Only run against the seeded disposable E2E profile.
test('standalone flow from menu to revision, return and final approval', async ({
  page,
  browser,
  baseURL,
}) => {
  test.skip(
    process.env.WORKFLOW_TEST_DATABASE !== 'disposable' ||
      !baseURL ||
      !['localhost', '127.0.0.1'].includes(new URL(baseURL).hostname),
    'Requires an isolated local server',
  );
  test.setTimeout(90000);
  async function login(user: Page, email: string) {
    const form = new LoginPage(user);
    await form.goto();
    await form.login(email, 'password123');
    await user.waitForURL((url) => !url.pathname.includes('/login'));
    const nav = user
      .getByRole('navigation')
      .filter({ has: user.getByRole('button', { name: '業務ワークフロー' }) });
    await nav.getByRole('button', { name: '業務ワークフロー' }).click();
    const path = user === page ? 'process' : 'tasks';
    await nav.locator('a[href="/workflow/' + path + '"]').click();
    await expect(user.locator('.wf h1')).toHaveText('ワークフロー');
  }
  const name = '規程改定 ' + Date.now();
  const admin = page.locator('.wf');
  const click = (label: string) => admin.getByRole('button', { name: label, exact: true }).click();
  await login(page, 'admin@example.com');
  await click('新規作成');
  await admin.getByLabel('フロー名').fill(name);
  await click('フォーム');
  await click('項目を追加');
  await admin.getByLabel('項目名').fill('変更理由');
  await admin.getByLabel('入力条件').selectOption('ALWAYS');
  const check = admin.getByRole('switch', { name: /承認チェック/ });
  await expect(check).not.toBeChecked();
  await check.check();
  await admin.getByLabel('チェック項目（必須）').fill('改定範囲を確認');
  await click('下書き保存');
  await expect(admin.locator('.feedback')).toContainText('下書きを保存しました');
  await admin.getByRole('row').filter({ hasText: name }).getByText('編集を再開').click();
  await click('検証して適用へ');
  await expect(admin.getByText(/自己承認禁止/).first()).toBeVisible();
  await click('この内容を適用');
  await expect(admin.locator('.feedback')).toContainText('v1 を適用しました');

  const user = await browser.newPage({ baseURL });
  try {
    await login(user, 'user01@example.com');
    const app = user.locator('.wf');
    await expect(app.getByRole('button', { name: 'フロー一覧' })).toHaveCount(0);
    await app.getByRole('button', { name: '申請する', exact: true }).click();
    await app.getByText(name, { exact: true }).click();
    await app.getByLabel('件名').fill(name);
    await app.getByLabel(/変更理由/).fill('規程の更新');
    await app.locator('form').getByRole('button', { name: '申請する' }).click();
    await expect(app.locator('.feedback')).toContainText(/申請しました.*案件 .*第1版.*承認 待ち/);
    const ticket = (await app.locator('.feedback').innerText()).match(/案件 ([a-f0-9-]+)/)?.[1];
    expect(ticket).toBeTruthy();
    const open = async () => {
      await admin.getByRole('button', { name: /受信箱/ }).click();
      await admin.getByRole('row').filter({ hasText: name }).getByText('開く').click();
      await expect(admin.getByRole('button', { name: '承認する' })).toBeDisabled();
    };
    await open();
    await admin.getByLabel(/コメント/).fill('適用範囲を追記');
    await click('差戻し');
    await expect(admin.locator('.feedback')).toContainText('差し戻しました');
    await app.getByRole('button', { name: '更新', exact: true }).click();
    await expect(app.getByLabel(/変更理由/)).toHaveValue('規程の更新');
    await app.getByLabel(/変更理由/).fill('規程の更新（全社）');
    await app.getByRole('button', { name: '再申請する' }).click();
    await expect(app.locator('.feedback')).toContainText('再申請しました');
    await expect(app.locator('.feedback')).toContainText(ticket!);
    await open();
    await admin.getByRole('checkbox', { name: /改定範囲を確認/ }).check();
    await click('承認する');
    await expect(admin.locator('.feedback')).toContainText(/承認しました.*第2版.*承認完了/);
    await page.reload();
    await click('案件一覧');
    await admin.getByRole('row').filter({ hasText: name }).getByText('開く').click();
    await expect(admin.getByText(/確認済み.*改定範囲を確認/)).toBeVisible();
    await expect(admin.getByText('規程の更新（全社）')).toBeVisible();
  } finally {
    await user.close();
  }
});
