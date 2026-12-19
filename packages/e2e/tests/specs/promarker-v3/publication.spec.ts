import { expect, test } from '@playwright/test';
import { LoginPage } from '../../pages/auth/login.page';

// Writes real publication history. Enable only on a disposable server with a dedicated publisher.
test('only direct publication makes a tested Web revision available for generation', async ({
  page,
  baseURL,
}) => {
  test.skip(
    process.env.PROMARKER_PUBLICATION_TEST !== 'disposable' ||
      !baseURL ||
      !['localhost', '127.0.0.1'].includes(new URL(baseURL).hostname),
    'Requires a disposable local catalog',
  );
  test.setTimeout(90000);
  const login = new LoginPage(page);
  await login.goto();
  await login.login(process.env.PROMARKER_E2E_USER!, process.env.PROMARKER_E2E_PASSWORD!);
  await page.waitForURL((url) => !url.pathname.includes('/login'));
  const slug = 'publication-' + Date.now();
  const click = (name: string) => page.getByRole('button', { name, exact: true }).click();
  await page.goto('/promarker/stencils');
  await click('新規作成');
  await page.getByLabel('ステンシル名', { exact: true }).fill('受注処理');
  const id = page.getByLabel('ステンシル ID', { exact: true });
  await page.getByRole('dialog').getByLabel('カテゴリ').selectOption('/samples');
  await id.fill('hello-world');
  await click('作成して編集');
  await expect(page.getByText(/同じ ID のステンシルがあります/)).toBeVisible();
  await id.fill(slug);
  await click('作成して編集');
  await expect(page.getByRole('heading', { name: new RegExp(slug) })).toBeVisible();
  await expect(page.getByText('未公開', { exact: true })).toBeVisible();
  await click('テスト入力へ');
  await page.getByLabel('テスト入力（JSON）').fill(JSON.stringify({ message: '受注済み' }));
  await click('テストを実行');
  await expect(page.locator('article pre')).toContainText('受注済み', { timeout: 25000 });
  page.once('dialog', (d) => d.accept());
  await click('版を確定');
  await expect(page.getByText(/を確定しました/)).toBeVisible({ timeout: 25000 });
  const detail = page.url();
  const search = async () => {
    await page.goto('/promarker/catalog');
    await page.getByRole('searchbox').fill(slug);
  };
  await search();
  await expect(page.getByText('利用できる公開版はありません。')).toBeVisible();
  await page.goto(detail);
  await expect(page.getByLabel('公開先', { exact: true })).toHaveValue('team:demo');
  page.once('dialog', (d) => d.accept());
  await click('直接公開');
  await expect(page.getByText(/team:demo に公開しました/)).toBeVisible();
  await search();
  await page.getByRole('button', { name: new RegExp(slug) }).click();
  await page.locator('.rv-catalog label input').fill('受注済み');
  await click('生成');
  await expect(page.locator('.pm-source')).toContainText('受注済み');
  const download = page.waitForEvent('download');
  await page.getByTestId('download-zip-btn').click();
  expect((await download).suggestedFilename()).toContain(slug);
  await page.locator('.rv-catalog label input').fill('変更');
  await expect(page.getByTestId('download-zip-btn')).toBeDisabled();
});
