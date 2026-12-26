import { InternationalizationProvider } from '@astryxdesign/core/i18n'
import koKR from '@astryxdesign/core/locales/ko-KR.generated.js'
import { Theme } from '@astryxdesign/core/theme'
import { theme } from './theme.js'
import { useThemeMode } from './themeMode.js'

export default function Providers({ children }) {
  const mode = useThemeMode((state) => state.mode)
  return (
    <InternationalizationProvider locale="ko-KR" messages={{ 'ko-KR': koKR }}>
      <Theme theme={theme} mode={mode === 'auto' ? 'system' : mode}>{children}</Theme>
    </InternationalizationProvider>
  )
}
