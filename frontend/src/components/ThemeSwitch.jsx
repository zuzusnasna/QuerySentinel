import { useState } from 'react'
import Icon from './Icon.jsx'

const THEMES = [
  { key: 'light', label: '라이트', icon: 'sun' },
  { key: 'dark', label: '다크', icon: 'moon' },
  { key: 'auto', label: '자동', icon: 'device' },
]

function apply(theme) {
  if (theme === 'auto') delete document.documentElement.dataset.theme
  else document.documentElement.dataset.theme = theme
  try {
    localStorage.setItem('theme', theme)
  } catch { /* 저장하지 못해도 지금 화면에는 적용된다 */ }
}

/** 화면 모드를 고른다. 자동은 기기 설정을 따른다. 처음 적용은 public/theme.js가 한다. */
export default function ThemeSwitch() {
  const [theme, setTheme] = useState(document.documentElement.dataset.theme ?? 'auto')

  function choose(next) {
    setTheme(next)
    apply(next)
  }

  return (
    <div className="segmented theme" role="group" aria-label="화면 모드">
      {THEMES.map(({ key, label, icon }) => (
        <button key={key} type="button" title={label} aria-pressed={theme === key} onClick={() => choose(key)}><Icon name={icon} /><span className="visually-hidden">{label}</span></button>
      ))}
    </div>
  )
}
