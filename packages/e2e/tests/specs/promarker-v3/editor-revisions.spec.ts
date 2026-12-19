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
  const file = page.getByText('hello.ftl', { exact: true }).first();
  if (!(await file.isVisible())) await page.getByText('files', { exact: true }).first().click();
  await file.click();
  const template = page.locator('.cm-content').first();
  await expect(template).toContainText('Hello World Template');
  await template.click();
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.press('Backspace');
  await expect(template).toHaveText('');
  await page.getByTitle('作業版を保存').click();
  await expect(page.getByRole('heading', { name: '/samples/hello-world' })).toBeVisible();
  expect(work().files['files/hello.ftl']).toBe('');
  await page.reload();
  await page.getByRole('button', { name: '編集', exact: true }).click();
  await page.locator('.rv-grid article select').selectOption('files/hello.ftl');
  await expect(page.locator('.rv-grid textarea')).toHaveValue('');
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
