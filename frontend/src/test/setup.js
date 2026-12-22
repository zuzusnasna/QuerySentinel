import { cleanup } from '@testing-library/react'
import { afterEach, vi } from 'vitest'
import { useSignOutStore } from '../api/signOutStore.js'

// jsdom에는 없다. 차트는 기본 너비로 그린다
globalThis.ResizeObserver ??= class {
  observe() {}
  disconnect() {}
}

afterEach(() => {
  cleanup()
  useSignOutStore.setState(useSignOutStore.getInitialState(), true)
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})
