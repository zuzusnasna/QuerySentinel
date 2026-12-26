import { ToggleButton } from '@astryxdesign/core/ToggleButton'
import { chooseThemeMode, useThemeMode } from '../themeMode.js'
import Icon from './Icon.jsx'

const THEMES = [
  { key: 'light', label: '라이트', icon: 'sun' },
  { key: 'dark', label: '다크', icon: 'moon' },
  { key: 'green', label: '초록', icon: 'terminal' },
]

/** 화면 모드를 고른다. 고르기 전에는 기기 설정을 따르고, 그때 보이는 쪽을 눌린 것으로 표시한다. */
export default function ThemeSwitch() {
  const mode = useThemeMode((state) => state.mode)
  const shown = mode !== 'auto' ? mode : window.matchMedia?.('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'
  return (
    <div className="theme" role="group" aria-label="화면 모드">
      {THEMES.map(({ key, label, icon }) => (
        <ToggleButton key={key} label={label} tooltip={label} icon={<Icon name={icon} />} isIconOnly
          isPressed={shown === key} onPressedChange={() => chooseThemeMode(key)} />
      ))}
    </div>
  )
}
