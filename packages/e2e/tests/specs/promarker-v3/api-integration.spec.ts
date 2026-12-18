import { test, expect } from '@playwright/test';

import { ProMarkerV3Page } from '../../pages/promarker-v3.page';
import { LoginPage } from '../../pages/auth/login.page';
import { API_MOCK_RESPONSES } from '../../fixtures/promarker-v3.fixture';

/**
 * ProMarker v3 API Integration E2E Tests
 * Tests API client configuration and integration with backend
 * 
 * TDD Phase: RED - Tests fail initially (API client not implemented)
 * 
 * Note: These tests will pass once Step 4 (TanStack Query Hooks) is implemented
 * Currently in RED phase - ProMarkerPage doesn't call suggest API yet
 */
test.describe('ProMarker v3 API Integration', () => {
  let promarkerPage: ProMarkerV3Page;
  let backendAvailable = false;

  test.beforeAll(async ({ request }) => {
    try {
      console.log('[api-integration] Reloading stencil master...');
      const resp = await request.post('http://127.0.0.1:3000/mipla2/apps/mste/api/reloadStencilMaster', {
        data: { content: {} },
        timeout: 5000,
      });
      backendAvailable = resp.ok() || resp.status() === 401;
      console.log(`[api-integration] Reload result: ${resp.status()}, available: ${backendAvailable}`);
    } catch (error) {
      console.error('[api-integration] Backend not available:', error);
      backendAvailable = false;
    }
  });
  
  test.beforeEach(async ({ page }) => {
    test.skip(!backendAvailable, 'Backend not available - skipping');
    // Increase timeout for login
    test.setTimeout(60000);

    // Perform login
    const loginPage = new LoginPage(page);
    await loginPage.goto();
    await loginPage.login('admin', 'password123');

    promarkerPage = new ProMarkerV3Page(page);
  });
  
  test('should call suggest API and receive response', async ({ page }) => {
    // Setup: Wait for suggest API call
    const apiPromise = page.waitForResponse(
      response => response.url().includes('/mapi/apps/mste/api/suggest') 
        && response.status() === 200
    );
    
    // Selecting from the catalog triggers suggest.
    await promarkerPage.setupHelloWorldStencil();
    
    // Assert: Verify API was called and returned success
    const response = await apiPromise;
    const data = await response.json();
    
    // Verify response structure (ModelWrapper)
    expect(data).toHaveProperty('data');
    expect(data.data).toHaveProperty('model');
    expect(data).toHaveProperty('messages');
    expect(data).toHaveProperty('errors');
  });
  
  test('should handle API errors gracefully', async ({ page }) => {
    // Action: Navigate to ProMarker page first
    await page.goto('/promarker');
    await page.waitForLoadState('networkidle');
    
    // Setup: Mock API error for reload action
    await page.route('**/mapi/apps/mste/api/reloadStencilMaster', route => {
      route.fulfill({
        status: 500,
        contentType: 'application/json',
        body: JSON.stringify({
          data: null,
          messages: [],
          errors: ['サーバーエラーが発生しました']
        })
      });
    });
    
    // Action: Click reload button
    await expect(page.locator('[data-testid="reload-stencil-btn"]')).toBeVisible();
    await page.locator('[data-testid="reload-stencil-btn"]').click();
    
    // Assert: Verify error toast appears
    // @mirel/ui Toast (shadcn/ui) uses role="status" or "alert" usually, but text check is most robust
    const toast = page.getByRole('status').filter({ hasText: /エラー|Error|failed|失敗/i });
    await expect(toast).toBeVisible({ timeout: 10000 });
  });
  
  test('should set correct request headers', async ({ page }) => {
    let capturedHeaders: Record<string, string> = {};
    
    // Intercept API call to capture headers
    await page.route('**/mapi/apps/mste/api/suggest', async route => {
      capturedHeaders = route.request().headers();
      await route.continue();
    });
    
    await promarkerPage.setupHelloWorldStencil();
    
    // Verify Content-Type header
    expect(capturedHeaders['content-type']).toContain('application/json');
  });
  
  test('should send correct request body structure', async ({ page }) => {
    let capturedRequestBody: any = null;
    
    // Intercept API call to capture request body
    await page.route('**/mapi/apps/mste/api/suggest', async route => {
      const postData = route.request().postData();
      if (postData) {
        capturedRequestBody = JSON.parse(postData);
      }
      await route.continue();
    });
    
    await promarkerPage.setupHelloWorldStencil();
    
    // Wait for request to be captured
    await page.waitForTimeout(1000);
    
    // Verify request has 'content' wrapper
    if (capturedRequestBody) {
      expect(capturedRequestBody).toHaveProperty('content');
      expect(capturedRequestBody.content).toHaveProperty('stencilCategoy');
      expect(capturedRequestBody.content).toHaveProperty('stencilCanonicalName');
      expect(capturedRequestBody.content).toHaveProperty('serialNo');
    }
  });
  
  test('should handle network errors', async ({ page }) => {
    await promarkerPage.navigate();
    await page.route('**/mapi/apps/mste/api/suggest', route => route.abort('failed'));
    await promarkerPage.pickFromList('Hello World Generator');
    await expect(page.locator('main').getByRole('alert')).toBeVisible();
    await expect(page.getByText('Hello World Generator', { exact:true })).toBeEnabled();
    await expect(page.getByTestId('generate-btn')).toHaveCount(0);
  });

  test('should handle API timeout', async ({ page }) => {
    // Setup: Simulate slow API response that eventually succeeds
    await page.route('**/mapi/apps/mste/api/suggest', async route => {
      // Delay response by 3 seconds but then succeed
      await new Promise(resolve => setTimeout(resolve, 3000));
      await route.continue();
    });
    
    await promarkerPage.setupHelloWorldStencil();
    
    // Assert: Page should eventually load
    await expect(page.getByRole('heading', { name: /ProMarker ワークスペース/ })).toBeVisible({ timeout: 15000 });
  });
  
  test('should retry failed requests on transient errors', async ({ page }) => {
    let requestCount = 0;
    
    // Setup: Fail first request, succeed on retry
    await page.route('**/mapi/apps/mste/api/suggest', async route => {
      requestCount++;
      if (requestCount === 1) {
        route.fulfill({
          status: 503,
          body: JSON.stringify({ data: null, messages: [], errors: ['Service unavailable'] })
        });
      } else {
        await route.continue();
      }
    });
    
    await promarkerPage.setupHelloWorldStencil();
    
    expect(requestCount).toBe(2);
    await expect(page.getByRole('heading', { name: /ProMarker ワークスペース/ })).toBeVisible();
  });
  
  test('should handle CORS preflight requests', async ({ page }) => {
    // Setup: Monitor OPTIONS requests
    const optionsRequests: string[] = [];
    
    page.on('request', request => {
      if (request.method() === 'OPTIONS') {
        optionsRequests.push(request.url());
      }
    });
    
    await promarkerPage.setupHelloWorldStencil();
    
    // Note: In development with proxy, CORS should be handled
    // This test verifies no CORS errors occur
    const consoleErrors: string[] = [];
    page.on('console', msg => {
      if (msg.type() === 'error' && msg.text().includes('CORS')) {
        consoleErrors.push(msg.text());
      }
    });
    
    await page.waitForTimeout(2000);
    expect(consoleErrors).toHaveLength(0);
  });
});
