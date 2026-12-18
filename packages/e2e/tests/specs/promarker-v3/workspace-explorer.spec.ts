import { expect, test } from '@playwright/test';
import { LoginPage } from '../../pages/auth/login.page';

test.beforeEach(async ({ page }) => {
  const login = new LoginPage(page);
  await login.goto();
  await login.login('admin', 'password123');
  await page.waitForURL((url) => !url.pathname.includes('/login'));
  await page.goto('/promarker');
});

test('scope search to a use case, pin it and preview the generated revision', async ({ page }) => {
  const explorer = page.getByRole('complementary', { name: 'ステンシルエクスプローラー' });
  await explorer
    .getByRole('button', { name: /品質管理/ })
    .first()
    .click();
  await explorer
    .getByRole('button', { name: /依存関係の検査/ })
    .first()
    .click();
  await expect(page.locator('main')).not.toContainText('Hello World Generator');
  await explorer.getByRole('textbox').fill('python');
  const title = 'Python Domain Boundary';
  await explorer.getByRole('button', { name: title + 'をお気に入りに追加' }).click();
  await page.reload();
  await explorer.getByRole('button', { name: 'お気に入り', exact: true }).click();
  await explorer.getByText(title, { exact: true }).click();
  await page.getByTestId('param-forbidden').fill('requests');
  await page.getByTestId('json-edit-btn').click();
  await expect(page.getByTestId('json-textarea')).toHaveValue(/requests/);
  await page.getByTestId('json-cancel-btn').click();
  const download = page.waitForEvent('download');
  await page.getByTestId('generate-btn').click();
  expect(await (await download).failure()).toBeNull();
  const files = page.getByLabel('生成ファイル', { exact: true });
  await files.selectOption({ label: 'check_boundary.py' });
  await expect(page.locator('.pm-source')).toContainText('requests');
  await page.getByRole('button', { name: 'パラメータ入力' }).click();
  await page.getByTestId('param-forbidden').fill('sqlite3');
  await page.getByRole('button', { name: /生成結果.*未反映/ }).click();
  await expect(page.getByRole('button', { name: 'ZIP', exact: true })).toBeDisabled();
});

test('create a stencil, publish settings as a new revision and compare the preserved original', async ({
  page,
}) => {
  const slug = 'test-' + Date.now();
  const row = page.getByRole('article').filter({ hasText: slug });
  await page.getByTestId('manage-stencils-btn').click();
  await page.getByRole('button', { name: '新規作成' }).click();
  await page.getByLabel('ステンシル名', { exact: true }).fill('受注処理');
  await page.getByLabel('ステンシル ID', { exact: true }).fill(slug);
  await page.getByLabel('用途の階層').fill('業務/受注');
  await page.getByTitle('database', { exact: true }).click();
  await page.getByRole('button', { name: '作成して編集' }).click();
  await page.getByTitle('一覧へ戻る').click();
  await row.getByText('設定・改版').click();
  await expect(page.getByTitle('database', { exact: true })).toHaveAttribute('aria-pressed', 'true');
  await page.getByLabel('ステンシル名', { exact: true }).fill('受注明細');
  await page.getByRole('button', { name: '新しい版として保存' }).click();
  await expect(row).toContainText('受注明細');
  await row.getByRole('button', { name: /履歴 2/ }).click();
  await row.getByText('最新版と比較').click();
  await expect(page.getByRole('dialog')).toContainText('stencil-settings.yml');
  await page.keyboard.press('Escape');
  await row.getByText('使う', { exact: true }).first().click();
  await expect(page.getByTestId('param-message')).toHaveValue('Hello');
});
