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
  await page.getByLabel('メッセージ').fill('受注済み');
  await click('JSON 入力');
  await expect(page.getByLabel('テスト入力（JSON）')).toHaveValue(/受注済み/);
  await click('項目入力');
  await click('テストを実行');
  await expect(page.locator('article pre')).toContainText('受注済み', { timeout: 25000 });
  page.once('dialog', (d) => d.accept());
  await click('版を確定');
  await expect(page.getByText(/を確定しました/)).toBeVisible({ timeout: 25000 });
  const detail = page.url();
  const search = async () => {
    await page.goto('/promarker/catalog');
    await page.getByLabel('ステンシルを検索').fill(slug);
  };
  await search();
  await expect(page.getByText('検索結果 0 件')).toBeVisible();
  await page.goto(detail);
  await expect(page.getByLabel('公開先', { exact: true })).toHaveValue('team:demo');
  page.once('dialog', (d) => d.accept());
  await click('直接公開');
  await expect(page.getByText(/team:demo に公開しました/)).toBeVisible();
  await search();
  await expect(page.getByText('/samples/' + slug, { exact: true })).toBeVisible();
  await page.getByLabel('ステンシルを検索').fill('受注処理');
  const published = page.locator('.pm-entry').filter({ hasText: slug });
  await expect(published).toContainText('受注処理');
  await published.click();
  await page.locator('.rv-catalog label input').fill('受注済み');
  await click('生成');
  await expect(page.locator('.pm-source')).toContainText('受注済み');
  const download = page.waitForEvent('download');
  await page.getByTestId('download-zip-btn').click();
  expect((await download).suggestedFilename()).toContain(slug);
  await page.locator('.rv-catalog label input').fill('変更');
  await expect(page.getByTestId('download-zip-btn')).toBeDisabled();
});

test('Web access changes take effect for members without granting access in another tenant', async ({
  page,
  browser,
  baseURL,
}) => {
  test.skip(
    process.env.PROMARKER_PUBLICATION_TEST !== 'disposable' ||
      !process.env.PROMARKER_TEST_MEMBER_PASSWORD ||
      !process.env.PROMARKER_TEST_VISITOR_PASSWORD ||
      !baseURL ||
      !['localhost', '127.0.0.1'].includes(new URL(baseURL).hostname),
    'Requires isolated tenants and member accounts',
  );
  test.setTimeout(90000);
  const login = async (target: typeof page, id: string, pw: string) => {
    const form = new LoginPage(target);
    await form.goto();
    await form.login(id, pw);
    await target.waitForURL((url) => !url.pathname.includes('/login'));
  };
  await login(page, process.env.PROMARKER_E2E_USER!, process.env.PROMARKER_E2E_PASSWORD!);
  await page.goto('/promarker/reviews');
  await page.getByRole('button', { name: '公開先の利用権限' }).click();
  const recipient = page.getByRole('combobox', { name: '利用者', exact: true });
  await expect(recipient).not.toContainText('visitor');
  const setAccess = async (level: string, action: string) => {
    await recipient.selectOption('member');
    await page.getByLabel('変更後の権限').selectOption(level);
    page.once('dialog', (d) => d.accept());
    await page.getByRole('button', { name: action, exact: true }).click();
    await expect(page.locator('.rv-note')).toContainText('変更しました');
    await expect(recipient).toHaveValue('');
  };
  const viewer = await browser.newPage({ baseURL, ignoreHTTPSErrors: true });
  const other = await browser.newPage({ baseURL, ignoreHTTPSErrors: true });
  try {
    await login(viewer, 'member', process.env.PROMARKER_TEST_MEMBER_PASSWORD!);
    await login(other, 'visitor', process.env.PROMARKER_TEST_VISITOR_PASSWORD!);
    const search = async (target: typeof page) => {
      await target.goto('/promarker');
      await target.getByLabel('ステンシルを検索').fill('/demo/order');
    };
    await search(viewer);
    await expect(viewer.getByText('検索結果 0 件')).toBeVisible();
    await expect(viewer.getByTestId('manage-stencils-btn')).toHaveCount(0);
    await setAccess('READ', '権限を追加');
    await search(viewer);
    await viewer.getByText('/demo/order', { exact: true }).click();
    await expect(viewer.locator('.rv-catalog')).toContainText('生成権限');
    await expect(viewer.getByRole('button', { name: '生成', exact: true })).toHaveCount(0);
    await setAccess('GENERATE', '権限を変更');
    await search(other);
    await expect(other.getByText('検索結果 0 件')).toBeVisible();
    await search(viewer);
    await viewer.getByText('/demo/order', { exact: true }).click();
    await viewer.getByRole('button', { name: '生成', exact: true }).click();
    await expect(viewer.getByTestId('download-zip-btn')).toBeEnabled();
    await setAccess('NONE', '許可を取り消す');
    await viewer.getByRole('button', { name: '生成', exact: true }).click();
    await expect(viewer.getByRole('alert')).toContainText('利用権限');
    await expect(viewer.getByTestId('download-zip-btn')).toHaveCount(0);
    await search(viewer);
    await expect(viewer.getByText('検索結果 0 件')).toBeVisible();
  } finally {
    await viewer.close();
    await other.close();
  }
});
