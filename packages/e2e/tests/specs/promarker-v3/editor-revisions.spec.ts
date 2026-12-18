import { test, expect } from '@playwright/test'
import { LoginPage } from '../../pages/auth/login.page'

test('empty edits survive saving and restoring creates a separate revision', async ({ page }) => {
  test.setTimeout(90000)
  page.setDefaultTimeout(15000)
  const login = new LoginPage(page)
  await login.goto()
  await login.login('admin', 'password123')
  await page.waitForURL(url => !url.pathname.includes('/login'))
  page.on('dialog', dialog => dialog.accept())
  const editor = '/promarker/editor/samples/hello-world/'
  await page.goto(editor + '250913A?mode=edit')

  async function openTemplate() {
    const file = page.getByText('hello.ftl', { exact: true }).first()
    if (!(await file.isVisible())) await page.getByText('files', { exact: true }).first().click()
    await file.click()
    return page.locator('.cm-content').first()
  }

  async function save() {
    await expect(page.getByText('未保存', { exact: true })).toBeVisible()
    const response = page.waitForResponse(r => r.url().endsWith('/editor/save'))
    await page.locator('[title="保存"]').click()
    const result = await (await response).json()
    expect(result.errors).toEqual([])
    expect(result.data.success).toBe(true)
    const version: string = result.data.newSerial
    await page.waitForURL(url => url.pathname === editor + version)
    await page.reload()
    return version
  }

  const template = await openTemplate()
  await expect(template).toContainText('Hello World Template')
  await template.click()
  await page.keyboard.press('ControlOrMeta+a')
  await page.keyboard.press('Backspace')
  await expect(template).toHaveText('')
  const empty = await save()
  await expect(await openTemplate()).toHaveText('')

  await page.locator('[title="バージョン履歴"]').click()
  const dialog = page.getByRole('dialog')
  await dialog.getByText('250913A', { exact: true }).click()
  await dialog.locator('button:enabled').filter({ hasText: '復元' }).click()
  const restored = await save()
  expect(restored).not.toBe(empty)
  expect(restored).not.toBe('250913A')
  await expect(await openTemplate()).toContainText('Hello World Template')

  await page.goto('/promarker')
  await page.getByTestId('category-select').click()
  await page.getByRole('option', { name: 'Sample Stencils', exact: true }).click()
  await page.getByTestId('stencil-select').click()
  await page.getByRole('option', { name: 'Hello World Generator', exact: true }).click()
  await expect(page.getByTestId('serial-select')).toContainText(restored)
  await page.getByTestId('param-language').selectOption('ja')
  await page.getByTestId('param-userName').fill('Alice')
  const download = page.waitForEvent('download')
  const generation = page.waitForRequest(r => r.url().endsWith('/mste/api/generate'))
  await page.getByTestId('generate-btn').click()
  expect((await generation).postDataJSON().content.serialNo).toBe(restored)
  const zip = await download
  expect(await zip.failure()).toBeNull()
  expect(zip.suggestedFilename()).toMatch(/\.zip$/)
})
