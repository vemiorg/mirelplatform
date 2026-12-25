import { render, screen, within } from '@testing-library/react'
import { createMemoryRouter, RouterProvider } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'
import { router } from './router.config'

vi.mock('@/layouts/RootLayout', async () => {
  const { Outlet } = await import('react-router-dom')
  return { RootLayout: () => <main><Outlet /></main> }
})

const workflowRoutes = [
  ['/workflow', '業務ワークフロー'],
  ['/workflow/process', 'プロセス定義'],
  ['/workflow/tasks', '実行 / タスク一覧'],
  ['/workflow/audit', '監査ログ'],
] as const

function renderRoute(path: string) {
  const memoryRouter = createMemoryRouter(router.routes, {
    initialEntries: [path],
    hydrationData: { loaderData: { 'app-root': null } },
  })
  return render(<RouterProvider router={memoryRouter} />)
}

describe('workflow routes', () => {
  it.each(workflowRoutes)('%s shows development guidance in the app layout', (path, title) => {
    renderRoute(path)

    const main = within(screen.getByRole('main'))
    expect(main.getByRole('heading', { name: title, level: 1 })).toBeVisible()
    expect(main.getByText('開発中', { exact: true })).toBeVisible()
    expect(main.getByText(/現在開発中のため/)).toBeVisible()
    expect(main.getByRole('link', { name: 'ホームへ戻る' })).toHaveAttribute('href', '/home')
    expect(main.getByRole('link', { name: '製品ラインナップ' })).toHaveAttribute('href', '/products')
    for (const [otherPath, otherTitle] of workflowRoutes) {
      if (otherPath !== path) {
        expect(main.getByRole('link', { name: otherTitle })).toHaveAttribute('href', otherPath)
      }
    }
  })

  it('still shows 404 for an unknown workflow URL', () => {
    renderRoute('/workflow/unknown')

    expect(screen.getByRole('heading', { name: '404' })).toBeVisible()
  })
})
