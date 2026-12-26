import react from '@vitejs/plugin-react'
import { defineConfig } from 'vitest/config'

// 쓰지 않는 Astryx 컴포넌트의 한국어 문구는 싣지 않는다. 그 컴포넌트를 쓰게 되면 여기서 빼야 영어로 나오지 않는다.
const UNUSED_MESSAGES = /^\s*['"]@astryx\.(powersearch|comments?|commentComposer|richTextEditor|mediaPlayer|transferList\w*|tokenizer|codeDiff|emojiPicker|chat\w*|chart|lightbox|carousel|calendar|date\w*Input|timeInput|commandPalette|multiSelector|listInput|tour|rating|slider|stepper|step|sideNav\w*|mobileNav|resizable|markdownHeadingLinks)\..*\n/gm

const trimMessages = {
  name: 'trim-astryx-messages',
  transform(code, id) {
    if (!id.endsWith('ko-KR.generated.js')) return
    const trimmed = code.replace(UNUSED_MESSAGES, '')
    if (trimmed === code) this.error('Astryx 문구 파일 형식이 바뀌어 걸러지지 않았다')
    return { code: trimmed, map: null }
  },
}

// https://vite.dev/config/
export default defineConfig({
  plugins: [react(), trimMessages],
  server: {
    // 백엔드에 CORS를 열지 않고 개발 서버가 대신 전달한다
    proxy: { '/api': 'http://localhost:8081' },
  },
  test: {
    testTimeout: 15000,
    environment: 'jsdom',
    setupFiles: './src/test/setup.js',
  },
})
