import { cleanup, configure } from '@testing-library/react'
import { afterEach, vi } from 'vitest'
import { useSignOutStore } from '../api/signOutStore.js'

// 화면 조각을 처음 불러올 때 Astryx 모듈 변환까지 기다려야 해서 기본 1초로는 모자란다
configure({ asyncUtilTimeout: 5000 })

// jsdom에는 없다. 차트는 기본 너비로 그린다
globalThis.ResizeObserver ??= class {
  observe() {}
  unobserve() {}
  disconnect() {}
}

// Astryx는 화면 낭독용 빈 영역(role=alert, status)을 body에 만들어 둔다. 화면의 오류 안내와 겹쳐 잡히지 않게 테스트에서는 역할을 뺀다
new MutationObserver(() => {
  document.querySelectorAll('[data-astryx-live-region][role]').forEach((region) => region.removeAttribute('role'))
}).observe(document.body, { childList: true, subtree: true })

afterEach(() => {
  cleanup()
  useSignOutStore.setState(useSignOutStore.getInitialState(), true)
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})
