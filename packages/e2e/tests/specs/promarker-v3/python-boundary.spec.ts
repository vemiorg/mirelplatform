import { test, expect } from '@playwright/test'
import { LoginPage } from '../../pages/auth/login.page'

test('generate the Python boundary workspace from the bundled sample', async ({ page }) => {
  const login = new LoginPage(page)
  await login.goto()
  await login.login('admin', 'password123')
  await page.waitForURL(url => !url.pathname.includes('/login'))
  await page.goto('/promarker')
  await page.getByTestId('category-select').click()
  await page.getByRole('option', { name: 'Sample Stencils', exact: true }).click()
  await page.getByTestId('stencil-select').click()
  await page.getByRole('option', { name: 'Python Domain Boundary', exact: true }).click()
  await expect(page.getByTestId('serial-select')).toContainText('261218A')
  await expect(page.getByTestId('param-forbidden')).toHaveValue('sqlite3')
  await page.getByTestId('param-forbidden').fill('requests')
  const request = page.waitForRequest(r => r.url().endsWith('/mste/api/generate'))
  const download = page.waitForEvent('download')
  await page.getByTestId('generate-btn').click()
  expect((await request).postDataJSON().content).toMatchObject({
    stencilCanonicalName: '/samples/python-boundary',
    serialNo: '261218A',
    forbidden: 'requests',
  })
  const zip = await download
  expect(await zip.failure()).toBeNull()
  expect(zip.suggestedFilename()).toMatch(/\.zip$/)
})
