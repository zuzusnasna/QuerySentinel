import { create } from 'zustand'

/** 고른 화면 모드. 'auto'면 기기 설정을 따른다. 처음 적용은 public/theme.js가 한다. */
export const useThemeMode = create(() => ({ mode: document.documentElement.dataset.theme ?? 'auto' }))

export function chooseThemeMode(mode) {
  if (mode === 'auto') delete document.documentElement.dataset.theme
  else document.documentElement.dataset.theme = mode
  try {
    localStorage.setItem('theme', mode)
  } catch { /* 저장소를 쓸 수 없으면 이번에만 적용한다 */ }
  useThemeMode.setState({ mode })
}
