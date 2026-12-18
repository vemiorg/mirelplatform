import { TooltipProvider } from '@mirel/ui'
import type { ComponentType } from 'react'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import type { NavigationConfig } from '@/app/navigation.schema'
import { createMemoryRouter, RouterProvider } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'

// Mock menu API
vi.mock('@/lib/api/menu', () => ({
  getMenuTree: vi.fn().mockResolvedValue([]),
}))

const mockNavigation: NavigationConfig = {
  brand: {
    name: 'mirelplatform',
    shortName: 'Mirel',
  },
  primary: [
    { id: 'home', label: 'ホーム', path: '/home' },
    { id: 'promarker', label: 'ProMarker', path: '/promarker' },
    { id: 'catalog', label: 'UIカタログ', path: '/catalog' },
    { id: 'sitemap', label: 'サイトマップ', path: '/sitemap' },
  ],
  secondary: [],
  quickLinks: [],
  inDevelopment: [],
  globalActions: [
    { id: 'theme-toggle', type: 'theme' },
  ],
}

let RootLayout: ComponentType
let queryClient: QueryClient

describe('RootLayout', () => {
  beforeAll(async () => {
    RootLayout = (await import('../RootLayout')).RootLayout
  })

  beforeEach(() => {
    vi.stubGlobal('matchMedia', () => ({ matches: false }))
    vi.clearAllMocks()
    queryClient = new QueryClient({
      defaultOptions: {
        queries: { retry: false },
      },
    })
  })

  afterEach(() => {
    cleanup()
    vi.unstubAllGlobals()
  })

  afterAll(() => {
    vi.resetModules()
  })

  it('renders navigation links from configuration with active state', () => {
    const router = createMemoryRouter([{
      id: 'layout',
      element: <RootLayout />,
      loader: () => mockNavigation,
      children: [{ path: '/catalog', element: <div>Catalog page</div> }],
    }], { initialEntries: ['/catalog'], hydrationData: { loaderData: { layout: mockNavigation } } })
    const { container } = render(
      <QueryClientProvider client={queryClient}>
        <TooltipProvider><RouterProvider router={router} /></TooltipProvider>
      </QueryClientProvider>
    )

    const catalogLinks = screen.getAllByRole('link', { name: 'UIカタログ' })
    expect(catalogLinks.some((link) => link.getAttribute('aria-current') === 'page')).toBe(true)
    expect(container.querySelector('header')).toBeTruthy()
    // expect(screen.getAllByLabelText('テーマ切替').length).toBeGreaterThan(0)
  })
})
