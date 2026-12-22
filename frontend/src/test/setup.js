import { cleanup } from '@testing-library/react'
import { afterEach, vi } from 'vitest'

// jsdom에는 없다. 차트는 기본 너비로 그린다
globalThis.ResizeObserver ??= class {
  observe() {}
  disconnect() {}
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})
