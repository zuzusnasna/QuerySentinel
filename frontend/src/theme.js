import { defineTheme } from '@astryxdesign/core/theme'

// 고친 뒤 npm run theme으로 querysentinel.js·css를 다시 만든다. 앱은 만든 파일을 읽는다(실행 중 스타일 주입 없음).
// 색의 원본은 index.css다. 화면 모드는 거기의 light-dark()가 따르므로 여기서는 이름만 잇는다
export const theme = defineTheme({
  name: 'querysentinel',
  tokens: {
    '--color-accent': 'var(--ink)',
    '--color-on-accent': 'var(--bg)',
    '--color-accent-muted': 'var(--tint)',
    '--color-text-primary': 'var(--ink)',
    '--color-text-secondary': 'var(--muted)',
    '--color-text-accent': 'var(--ink)',
    '--color-icon-primary': 'var(--ink)',
    '--color-icon-secondary': 'var(--muted)',
    '--color-background-body': 'var(--bg)',
    '--color-background-surface': 'var(--card)',
    '--color-background-card': 'var(--card)',
    '--color-background-popover': 'var(--card)',
    '--color-background-muted': 'var(--tint)',
    '--color-border': 'var(--line)',
    '--color-border-emphasized': 'var(--field)',
    '--color-border-control': 'var(--field)',
    '--color-error': 'var(--fail)',
    '--color-error-muted': 'var(--fail-tint)',
    '--color-warning': 'var(--warn)',
    '--color-warning-muted': 'var(--warn-tint)',
    '--color-success': 'var(--ok)',
    '--color-success-muted': 'var(--ok-tint)',
    '--radius-inner': '2px',
    '--radius-element': '2px',
    '--radius-container': '2px',
    '--radius-page': '2px',
    '--font-family-body': "'Gothic A1', 'Malgun Gothic', system-ui, sans-serif",
    '--font-family-heading': "'Gothic A1', 'Malgun Gothic', system-ui, sans-serif",
    '--font-family-code': 'var(--mono)',
    // 본문 16px, 보조 15px. Astryx 기본값(14px, 12px)은 한글이 작다
    '--font-size-base': '1rem',
    '--font-size-sm': '0.9375rem',
    // 누르는 자리는 44px을 지킨다
    '--size-element-sm': '44px',
    '--size-element-md': '44px',
    '--size-element-lg': '46px',
  },
})
