import { ToggleButton } from '@astryxdesign/core/ToggleButton'
import { chooseThemeMode, useThemeMode } from '../themeMode.js'
import Icon from './Icon.jsx'

const THEMES = [
  { key: 'light', label: '라이트', icon: 'sun' },
  { key: 'dark', label: '다크', icon: 'moon' },
  { key: 'green', label: '초록', icon: 'terminal' },
  { key: 'auto', label: '자동', icon: 'device' },
]

/** 화면 모드를 고른다. 자동은 기기 설정을 따른다. */
export default function ThemeSwitch() {
  const mode = useThemeMode((state) => state.mode)
  return (
    <div className="theme" role="group" aria-label="화면 모드">
      {THEMES.map(({ key, label, icon }) => (
        <ToggleButton key={key} label={label} tooltip={label} icon={<Icon name={icon} />} isIconOnly
          isPressed={mode === key} onPressedChange={() => chooseThemeMode(key)} />
      ))}
    </div>
  )
}
