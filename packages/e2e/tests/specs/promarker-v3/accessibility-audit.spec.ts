import { test, expect } from '@playwright/test';
import { LoginPage } from '../../pages/auth/login.page';
import { ProMarkerV3Page } from '../../pages/promarker-v3.page';
import { AccessibilityUtils } from '../../utils/accessibility';

test.describe('ProMarker v3 Accessibility Audit @a11y', () => {
  test.beforeEach(async ({ page }) => {
    const login = new LoginPage(page);
    await login.goto();
    await login.login('admin', 'password123');
    await new ProMarkerV3Page(page).navigate();
    await expect(page.getByRole('heading', { level: 1, name: 'ProMarker', exact: true })).toBeVisible();
  });

  test('stencil explorer', async ({ page }) => {
    await page.getByRole('button', { name: '一覧', exact: true }).click();
    await expect(page.getByText('Hello World Generator', { exact: true })).toBeVisible();
    await AccessibilityUtils.runProMarkerAccessibilityScan(page);
  });

  test('JSON editor dialog', async ({ page }) => {
    await page.getByTestId('json-edit-btn').click();
    await expect(page.getByRole('dialog', { name: /実行条件/ })).toBeVisible();
    await AccessibilityUtils.runProMarkerAccessibilityScan(page);
  });
});
