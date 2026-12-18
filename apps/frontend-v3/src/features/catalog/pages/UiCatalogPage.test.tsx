import { render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'

import { UiCatalogPage } from './UiCatalogPage'

describe('UiCatalogPage', () => {
  afterEach(() => { vi.unstubAllGlobals() })

  it('displays component catalog sections', () => {
    // jsdom does not implement the size observer used by Radix controls.
    vi.stubGlobal('ResizeObserver', class {
      observe() {}
      unobserve() {}
      disconnect() {}
    })
    render(<UiCatalogPage />)

    expect(screen.getByRole('heading', { name: 'UI コンポーネントカタログ' })).toBeInTheDocument()
    for (const name of [/Primitives/, /Form Controls/, /Feedback & Overlays/, /Layout & Data/]) {
      expect(screen.getByRole('heading', { name })).toBeInTheDocument()
    }
    for (const title of ['Buttons', 'Inputs & Textareas', 'Toast Notifications']) {
      expect(screen.getByText(title)).toBeInTheDocument()
    }
  })
})
