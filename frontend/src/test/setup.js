import { cleanup } from '@testing-library/react'
import { afterEach, vi } from 'vitest'
import { useSignOutStore } from '../api/signOutStore.js'

// jsdom에는 없다. 차트는 기본 너비로 그린다
globalThis.ResizeObserver ??= class {
  observe() {}
  unobserve() {}
  disconnect() {}
}

afterEach(() => {
  cleanup()
  // Astryx가 body에 만드는 안내 영역은 언마운트 뒤에도 남아 다음 테스트의 role=alert와 겹친다
  document.querySelectorAll('[data-astryx-live-region]').forEach((region) => region.remove())
  useSignOutStore.setState(useSignOutStore.getInitialState(), true)
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})
