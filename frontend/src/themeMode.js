import { create } from 'zustand'

/** 고른 화면 모드. 'auto'면 기기 설정을 따른다. 처음 적용은 public/theme.js가 한다. */
export const useThemeMode = create(() => ({ mode: document.documentElement.dataset.palette ?? document.documentElement.dataset.theme ?? 'auto' }))

export function chooseThemeMode(mode) {
  // 초록은 어두운 화면에 색만 덮는다. data-theme은 Astryx가 light/dark로 다시 쓰므로 따로 둔다
  const { dataset } = document.documentElement
  if (mode === 'green') dataset.palette = mode
  else delete dataset.palette
  if (mode === 'auto') delete dataset.theme
  else dataset.theme = mode === 'green' ? 'dark' : mode
  try {
    localStorage.setItem('theme', mode)
  } catch { /* 저장소를 쓸 수 없으면 이번에만 적용한다 */ }
  useThemeMode.setState({ mode })
}
