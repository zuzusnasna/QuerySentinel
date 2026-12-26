import { InternationalizationProvider } from '@astryxdesign/core/i18n'
import koKR from '@astryxdesign/core/locales/ko-KR.generated.js'
import { Theme } from '@astryxdesign/core/theme'
import { querysentinelTheme } from './querysentinel.js'
import { useThemeMode } from './themeMode.js'

export default function Providers({ children }) {
  const mode = useThemeMode((state) => state.mode)
  return (
    <InternationalizationProvider locale="ko-KR" messages={{ 'ko-KR': koKR }}>
      <Theme theme={querysentinelTheme} mode={mode === 'auto' ? 'system' : mode === 'green' ? 'dark' : mode}>{children}</Theme>
    </InternationalizationProvider>
  )
}
