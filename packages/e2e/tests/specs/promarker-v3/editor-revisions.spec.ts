import { test, expect } from '@playwright/test';
import { LoginPage } from '../../pages/auth/login.page';
import { workingCopy } from './working-copy';

test('empty edits survive saving and reloading without changing the generation version', async ({ page }) => {
  const login = new LoginPage(page);
  await login.goto();
  await login.login(
    process.env.PROMARKER_E2E_USER ?? 'admin',
    process.env.PROMARKER_E2E_PASSWORD ?? 'password123',
  );
  await page.waitForURL((url) => !url.pathname.includes('/login'));
  page.on('dialog', (dialog) => dialog.accept());
  const work = await workingCopy(page);
  await page.goto('/promarker/editor/samples/hello-world/250913A?mode=edit');
  await page.locator('.cm-content').waitFor();
  const viewport = page.locator('.cw-code .cm-scroller');
  const scrollTop = () => viewport.evaluate((el) => el.scrollTop);
  await expect.poll(() => viewport.evaluate((el) => el.scrollHeight > el.clientHeight)).toBe(true);
  await viewport.evaluate((el) => {
    el.scrollTop = el.scrollHeight;
  });
  await expect.poll(scrollTop).toBeGreaterThan(100);
  const file = page.locator('.cw-files').getByText('hello.ftl', { exact: true });
  if (!(await file.isVisible())) await page.getByRole('button', { name: 'ファイルツリー' }).click();
  await file.click();
  const template = page.locator('.cm-content').first();
  await expect(template).toContainText('Hello World Template');
  await page.getByRole('tab', { name: 'stencil-settings.yml' }).click();
  await expect.poll(scrollTop).toBeGreaterThan(100);
  await page.getByRole('tab', { name: 'hello.ftl' }).click();
  await template.click();
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.press('Backspace');
  await expect(template).toHaveText('');
  await page.getByTitle('作業版を保存').click();
  await expect(page.locator('.rv-saved')).toContainText('作業版を保存しました');
  await expect(template).toHaveText('');
  expect(work().files['files/hello.ftl']).toBe('');
  await page.reload();
  await page.locator('.cm-content').waitFor();
  if (!(await file.isVisible())) await page.getByRole('button', { name: 'ファイルツリー' }).click();
  await file.click();
  await expect(template).toHaveText('');
  await expect(page.getByRole('tab', { name: 'hello.ftl' })).toHaveAttribute('aria-selected', 'true');
  await page.goto('/promarker');
  await page.getByRole('button', { name: '一覧', exact: true }).click();
  await page.getByText('Hello World Generator', { exact: true }).click();
  await expect(page.getByTestId('serial-select')).toContainText('250913A');
  await expect(page.getByTestId('serial-select')).not.toContainText(work().key.serial);
  await page.getByTestId('param-language').selectOption('ja');
  await page.getByTestId('param-userName').fill('Alice');
  const generation = page.waitForRequest((r) => r.url().endsWith('/mste/api/generate'));
  await page.getByTestId('generate-btn').click();
  expect((await generation).postDataJSON().content.serialNo).toBe('250913A');
  const download = page.waitForEvent('download');
  await page.getByTestId('download-zip-btn').click();
  expect((await download).suggestedFilename()).toMatch(/\.zip$/);
});

test('editing preserves buffers, selections, settings and the saved work across navigation', async ({
  page,
  baseURL,
}) => {
  test.skip(
    process.env.PROMARKER_PUBLICATION_TEST !== 'disposable' ||
      !baseURL ||
      !['localhost', '127.0.0.1'].includes(new URL(baseURL).hostname),
    'Requires a disposable local catalog',
  );
  const login = new LoginPage(page);
  await login.goto();
  await login.login(process.env.PROMARKER_E2E_USER!, process.env.PROMARKER_E2E_PASSWORD!);
  await page.waitForURL((url) => !url.pathname.includes('/login'));
  await page.setViewportSize({ width: 1390, height: 865 });
  const slug = 'editor-' + Date.now();
  const button = (name: string) => page.getByRole('button', { name, exact: true });
  const open = () => page.locator('.cw-files').getByText('message.txt.ftl', { exact: true }).click();
  const editor = page.locator('.cm-content');
  const back = page.getByRole('link', { name: 'ステンシル管理へ戻る' });
  const row = page.getByRole('article').filter({ hasText: slug });
  await page.goto('/promarker/stencils');
  await button('新規作成').click();
  await page.getByLabel('ステンシル名', { exact: true }).fill('注文管理');
  await page.getByLabel('ステンシル ID', { exact: true }).fill(slug);
  await button('作成して編集').click();
  await expect(editor).toBeVisible();
  await page.locator('.cw-files summary').press('ArrowDown');
  await expect(page.locator('.cw-files').getByText('message.txt.ftl').locator('..')).toBeFocused();
  await page.keyboard.press('Enter');
  await expect(editor).toContainText('${message}');
  await editor.focus();
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.insertText('注文 ${message}');
  await page.getByRole('tab', { name: 'stencil-settings.yml' }).click();
  await page.getByRole('tab', { name: 'message.txt.ftl' }).click();
  await expect(editor).toContainText('注文');
  await button('元に戻す').click();
  await expect(editor).not.toContainText('注文');
  await button('やり直す').click();
  await expect(editor).toContainText('注文');
  const dialog = page.waitForEvent('dialog');
  page.once('dialog', (d) => d.dismiss());
  await back.click();
  expect((await dialog).message()).toContain('未保存');
  await expect(editor).toContainText('注文');
  await editor.focus();
  await page.keyboard.press('ControlOrMeta+s');
  await expect(page.locator('.rv-saved')).toBeVisible();
  await expect(editor).toBeFocused();
  await expect(editor).toContainText('注文');
  await page.getByTitle('参照に切り替え').click();
  await expect(editor).toHaveAttribute('contenteditable', 'false');
  await page.getByTitle('編集を再開').click();
  await expect(editor).toHaveAttribute('contenteditable', 'true');
  await page.getByTitle('検索・置換').click();
  await expect(page.locator('.cm-search')).toBeVisible();
  expect(
    await page
      .locator('.cw-code')
      .evaluate((el) => Math.abs(el.clientHeight - el.querySelector('.cm-editor')!.clientHeight)),
  ).toBeLessThan(2);
  await page.locator('.cm-search input[name=search]').fill('注文');
  await page.locator('.cm-search input[name=replace]').fill('出荷');
  await page.locator('.cm-search button[name=replaceAll]').click();
  await expect(editor).toContainText('出荷');
  await page.locator('.cm-search button[name=close]').click();
  await button('元に戻す').click();
  await expect(editor).toContainText('注文');
  await page.getByTitle('行へ移動').click();
  await page.locator('.cm-panel input').fill('1');
  await page.locator('.cm-panel input').press('Enter');
  await expect(page.locator('.cw-status')).toContainText('1 行 1 列');
  await page.getByTitle('全画面表示', { exact: true }).click();
  await expect(page.locator('.cw-wide')).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(page.locator('.cw-wide')).toHaveCount(0);
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(page.locator('.cw-files')).toHaveCount(0);
  await expect(editor).toBeVisible();
  expect(await page.locator('main').evaluate((el) => el.scrollWidth <= el.clientWidth)).toBe(true);
  await page.setViewportSize({ width: 1390, height: 865 });
  await back.click();
  await row.getByText('設定', { exact: true }).click();
  await page.getByRole('dialog').getByLabel('ステンシル名', { exact: true }).fill('注文管理改訂');
  await page.getByRole('dialog').getByText('作業版を保存').click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await expect(page.locator('.rv-saved')).toBeVisible();
  await back.click();
  await row.getByText('作業版を再開').click();
  await expect(editor).toContainText('注文管理改訂');
  await open();
  await expect(editor).toContainText('注文');
  await page.goto('/promarker/editor/samples/hello-world/250913A?mode=edit');
  await button('テスト生成').click();
  const language = page.getByRole('combobox', { name: /言語/ });
  await language.selectOption('en');
  await button('JSON 入力').click();
  await expect(page.getByLabel('テスト入力（JSON）')).toHaveValue(/"language": "en"/);
});

test('a copied stencil guards unsaved buffers and aligns its revision before saving', async ({
  page,
  baseURL,
}) => {
  test.skip(
    process.env.PROMARKER_PUBLICATION_TEST !== 'disposable' ||
      !baseURL ||
      !['localhost', '127.0.0.1'].includes(new URL(baseURL).hostname),
    'Requires a disposable local catalog',
  );
  const login = new LoginPage(page);
  await login.goto();
  await login.login(process.env.PROMARKER_E2E_USER!, process.env.PROMARKER_E2E_PASSWORD!);
  await page.waitForURL((url) => !url.pathname.includes('/login'));
  await page.setViewportSize({ width: 1390, height: 865 });
  const slug = 'copy-' + Date.now();
  const editor = page.locator('.cm-content');
  const button = (name: string) => page.getByRole('button', { name, exact: true });
  const file = page.locator('.cw-files').getByText('hello.ftl');
  const replace = async (text: string) => {
    await editor.focus();
    await page.keyboard.press('ControlOrMeta+a');
    await page.keyboard.insertText(text);
  };
  await page.goto('/promarker/stencils');
  await page
    .locator('article')
    .filter({ hasText: 'Hello World Generator' })
    .getByText('複製', { exact: true })
    .click();
  await page.getByLabel('ステンシル ID', { exact: true }).fill(slug);
  await button('作成して編集').click();
  await expect(editor).toBeVisible();
  await page.getByLabel('版番号').fill('261220Q');
  await expect(page.locator('.rv-grid aside dl')).toContainText('261220Q');
  await expect(editor).toContainText('261220Q');
  await replace('stencil:\n  config:\n    id: /samples/' + slug + '\n    name: コピー\n    serial: 261220Z');
  await expect(button('作業版を保存')).toBeDisabled();
  await button('設定を 261220Q に合わせる').click();
  await expect(editor).toContainText('261220Q');
  await file.click();
  await replace('テスト\n<#if message??>');
  await page.locator('.cw-status').getByText('問題 1').click();
  await page.locator('.cw-issues button').first().click();
  await expect(page.locator('.cw-status')).toContainText('2 行 1 列');
  await replace('確定前の編集\n${message}');
  await button('変更内容').click();
  await button('テスト生成').click();
  await button('編集').click();
  await expect(editor).toContainText('確定前の編集');
  const url = page.url();
  const guard = async (action: () => Promise<unknown>, type: string) => {
    const dialog = page.waitForEvent('dialog');
    page.once('dialog', (d) => d.dismiss());
    await action();
    expect((await dialog).type()).toBe(type);
    await expect(page).toHaveURL(url);
    await expect(editor).toContainText('確定前の編集');
  };
  await guard(() => button('一覧へ戻る').click(), 'confirm');
  await guard(() => page.goBack({ timeout: 3000 }).catch(() => null), 'confirm');
  await guard(() => page.reload({ timeout: 3000 }).catch(() => null), 'beforeunload');
  let resume!: () => void;
  const ready = new Promise<void>((r) => {
    resume = r;
  });
  await page.route(
    '**/authoring/reviews/save',
    async (route) => {
      await ready;
      await route.continue();
    },
    { times: 1 },
  );
  await button('作業版を保存').click();
  try {
    await expect(button('一覧へ戻る')).toBeDisabled();
    await page.getByRole('link', { name: 'ステンシル管理へ戻る' }).click();
    await expect(page).toHaveURL(url);
  } finally {
    resume();
  }
  await expect(page.locator('.rv-saved')).toBeVisible();
  await page.reload();
  await expect(page.getByLabel('版番号')).toHaveValue('261220Q');
  await file.click();
  await expect(editor).toContainText('確定前の編集');
});
