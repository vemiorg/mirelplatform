import { expect, test } from '@playwright/test';
import { workingCopy } from './working-copy';
import { LoginPage } from '../../pages/auth/login.page';

test.beforeEach(async ({ page }) => {
  const login = new LoginPage(page);
  await login.goto();
  await login.login(
    process.env.PROMARKER_E2E_USER ?? 'admin',
    process.env.PROMARKER_E2E_PASSWORD ?? 'password123',
  );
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
  await page.getByRole('button', { name: 'プレビューを作成' }).click();
  const files = page.getByLabel('生成ファイル', { exact: true });
  await files.selectOption({ label: 'check_boundary.py' });
  await expect(page.locator('.pm-source')).toContainText('requests');
  const saveFile = page.getByTitle('このファイルを保存');
  const download = page.waitForEvent('download');
  await saveFile.click();
  expect((await download).suggestedFilename()).toBe('check_boundary.py');
  await page.getByRole('button', { name: 'パラメータ入力' }).click();
  await page.getByTestId('param-forbidden').fill('sqlite3');
  await page.getByRole('button', { name: /プレビュー.*未反映/ }).click();
  const zip = page.getByRole('button', { name: 'ZIP をダウンロード' });
  await expect(zip).toBeDisabled();
  await expect(saveFile).toBeDisabled();
  await page.getByRole('button', { name: 'プレビューを更新' }).click();
  await expect(zip).toBeEnabled();
  await files.selectOption({ label: 'check_boundary.py' });
  await expect(page.locator('.pm-source')).toContainText('sqlite3');
  await expect(saveFile).toBeEnabled();
});

test('create a working copy and compare the unpublished files', async ({ page }) => {
  const slug = 'test-' + Date.now();
  const copy = await workingCopy(page);
  await page.getByTestId('manage-stencils-btn').click();
  await page.getByRole('button', { name: '新規作成' }).click();
  await page.getByLabel('ステンシル名', { exact: true }).fill('受注処理');
  await page.getByLabel('ステンシル ID', { exact: true }).fill(slug);
  await page.getByLabel('用途の階層').fill('業務/受注');
  await page.getByTitle('database', { exact: true }).click();
  await page.getByRole('button', { name: '作成して編集' }).click();
  await expect(page.getByRole('heading', { name: new RegExp(slug) })).toBeVisible();
  expect(copy().files['stencil-settings.yml']).toContain('受注処理');
  expect(copy().files['stencil-settings.yml']).toContain('database');
  await expect(page.getByText('未公開', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: '直接公開' })).toHaveCount(0);
  await page.getByRole('button', { name: '変更内容' }).click();
  await page.getByRole('button', { name: '左右比較' }).click();
  await page.getByRole('button', { name: 'すべて閉じる' }).click();
  await page.getByRole('navigation', { name: '変更ファイル' }).getByText('stencil-settings.yml').click();
  await expect(page.locator('.rv-files > div > details[open]')).toHaveCount(1);
  await page.goto('/promarker/stencils');
  await expect(page.getByText('Hello World Generator', { exact: true })).toBeVisible();
  await expect(page.getByRole('article').filter({ hasText: slug }).getByText('作業版を再開')).toBeVisible();
  await page.goto('/promarker');
  await page.getByLabel('ステンシルを検索').fill(slug);
  await expect(page.getByText('検索結果 0 件')).toBeVisible();
});

test('switches between folders and flat results without showing both', async ({ page }) => {
  const explorer = page.getByRole('complementary', { name: 'ステンシルエクスプローラー' });
  const folder = explorer.getByRole('button', { name: /^アプリ開発/ });
  await folder.click();
  await expect(explorer.getByRole('button', { name: /^バックエンド/ })).toBeVisible();
  await expect(explorer.locator('.pm-entry')).toHaveCount(0);
  await explorer.getByRole('button', { name: '一覧', exact: true }).click();
  await expect(explorer.locator('.pm-folder')).toHaveCount(0);
  await expect(explorer.getByText('Hello World Generator', { exact: true })).toBeVisible();
  await explorer.getByRole('button', { name: '用途別', exact: true }).click();
  await explorer.getByRole('button', { name: /^バックエンド/ }).click();
  await explorer.getByRole('button', { name: /^サービス層/ }).click();
  await page.setViewportSize({ width: 320, height: 640 });
  await explorer.getByText('Spring Boot Service Generator (Sample)', { exact: true }).click();
  await expect(page.getByTestId('serial-select')).toBeInViewport();
  await expect(page.getByTestId('param-serviceId')).toBeVisible();
  await expect(page.getByTestId('category-select')).toHaveCount(0);
  expect(await page.locator('main').evaluate((el) => el.scrollWidth <= el.clientWidth)).toBe(true);
});

test('keeps a bundled PNG in the private working copy', async ({ page }) => {
  const slug = 'png-' + Date.now();
  const copy = await workingCopy(page);
  await page.getByTestId('manage-stencils-btn').click();
  await page.getByRole('button', { name: '新規作成' }).click();
  await page.getByLabel('ステンシル名', { exact: true }).fill(slug);
  await page.getByLabel('ステンシル ID', { exact: true }).fill(slug);
  const input = page.getByLabel('同梱するPNG');
  await input.setInputFiles({ name: 'fake.png', mimeType: 'image/png', buffer: Buffer.from('<svg/>') });
  await expect(page.getByRole('dialog').getByRole('alert')).toContainText('PNG');
  await input.setInputFiles({
    name: 'dot.png',
    mimeType: 'image/png',
    buffer: Buffer.from(
      'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=',
      'base64',
    ),
  });
  await expect(page.getByTitle('同梱アイコン')).toHaveAttribute('aria-pressed', 'true');
  await page.getByRole('button', { name: '作成して編集' }).click();
  await expect(page.getByRole('heading', { name: new RegExp(slug) })).toBeVisible();
  expect(copy().files['stencil-settings.yml']).toContain('iVBOR');
  await page.getByRole('button', { name: '編集', exact: true }).click();
  await expect(page.locator('.cm-content')).toContainText(/iVBOR/);
});

test('keeps custom tags on the working copy out of catalog filters', async ({ page }) => {
  const copy = await workingCopy(page);
  const slug = 'tags-' + Date.now();
  await page.getByTestId('manage-stencils-btn').click();
  await page.getByRole('button', { name: '新規作成' }).click();
  await page.getByLabel('ステンシル名', { exact: true }).fill(slug);
  await page.getByLabel('ステンシル ID', { exact: true }).fill(slug);
  const input = page.getByLabel('タグを追加');
  await input.fill('Python, ＰＹＴＨＯＮ');
  await input.press('Enter');
  await expect(page.getByRole('button', { name: 'Python を削除' })).toHaveCount(1);
  await input.fill(slug);
  await page.getByRole('button', { name: '作成して編集' }).click();
  await expect(page.getByRole('heading', { name: new RegExp(slug) })).toBeVisible();
  expect(copy().files['stencil-settings.yml']).toContain(slug);
  expect(copy().files['stencil-settings.yml']).toContain('Python');
  const select = async (name: string) => {
    await page.getByRole('button', { name: 'タグで絞り込み' }).click();
    const popup = page.getByRole('dialog');
    await popup.getByLabel('タグを検索').fill(name);
    await popup.getByText(name, { exact: true }).click();
    await page.keyboard.press('Escape');
  };
  await page.goto('/promarker');
  await select('Python');
  await expect(page.getByText('Python Domain Boundary', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'タグで絞り込み' }).click();
  await expect(page.getByRole('dialog').getByText(slug, { exact: true })).toHaveCount(0);
  await page.keyboard.press('Escape');
  await expect(page.getByText('Python Domain Boundary', { exact: true })).toBeVisible();
});
test('MCP entry uses the selected revision and the configured resource', async ({ page }) => {
  await page.route('**/apps/mste/editor/list', async (route) => {
    const response = await route.fetch();
    const json = await response.json();
    json.data.mcp = { enabled: true, resource: 'https://example.org/mipla2/mcp', scopes: ['promarker:read'] };
    await route.fulfill({ response, json });
  });
  await page.reload();
  await page.getByRole('button', { name: '一覧', exact: true }).click();
  await page.getByText('Python Domain Boundary', { exact: true }).click();
  await page.getByRole('button', { name: 'MCP', exact: true }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toContainText('promarker_describe');
  await expect(dialog).toContainText('/samples/python-boundary');
  await expect(dialog).toContainText('261218A');
  await expect(dialog.getByRole('link', { name: '接続を管理' })).toHaveAttribute(
    'href',
    'https://example.org/mipla2/mcp/connections',
  );
  await page.keyboard.press('Escape');
  await page.getByTestId('manage-stencils-btn').click();
  await page.getByRole('button', { name: 'MCP', exact: true }).click();
  await expect(dialog).toContainText('promarker_search');
});

test('ProMarker sidebar marks only the current page', async ({ page }) => {
  await page.setViewportSize({ width: 1390, height: 865 });
  const workspace = page.getByRole('link', { name: 'ワークスペース', exact: true });
  const list = page.getByRole('link', { name: 'ステンシル一覧', exact: true });
  const expand = async () => {
    const group = page.getByRole('button', { name: 'ProMarker', exact: true });
    await group.waitFor();
    if (!(await workspace.isVisible())) await group.click();
  };
  await expand();
  const checkList = async () => {
    await expect(list).toHaveAttribute('aria-current', 'page');
    await expect(workspace).not.toHaveAttribute('aria-current', 'page');
    await expect(workspace).not.toHaveClass(/bg-primary\/10/);
  };
  await expect(workspace).toHaveAttribute('aria-current', 'page');
  await list.click();
  await checkList();
  await page.reload();
  await expand();
  await checkList();
  await page.getByLabel('サイドバーを折りたたむ').click();
  await page.getByLabel('サイドバーを展開').click();
  await checkList();
  await workspace.click();
  await expect(workspace).toHaveAttribute('aria-current', 'page');
  await expect(list).not.toHaveAttribute('aria-current', 'page');
});
