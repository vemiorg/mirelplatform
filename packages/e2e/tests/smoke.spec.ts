import { test, expect } from '@playwright/test';
import { LoginPage } from './pages/auth/login.page';

test.describe('ProMarker Smoke Test @smoke', () => {
  test('opens the stencil explorer after login', async ({ page }) => {
    test.setTimeout(60000);
    const loginPage = new LoginPage(page);
    await loginPage.goto();
    await loginPage.login('admin', 'password123');

    await page.goto('/promarker');
    await expect(page).toHaveTitle(/ProMarker/i);
    await expect(page.getByRole('heading', { level: 1, name: 'ProMarker', exact: true })).toBeVisible({
      timeout: 15000,
    });
    const explorer = page.getByRole('complementary', { name: 'ステンシルエクスプローラー' });
    await expect(explorer.getByRole('textbox', { name: 'ステンシルを検索' })).toBeEditable();
    await expect(explorer.getByRole('button', { name: '一覧', exact: true })).toBeEnabled();
    await page.screenshot({ path: 'test-results/smoke-test.png', fullPage: true });
  });
});
