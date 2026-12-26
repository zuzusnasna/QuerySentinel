import react from '@vitejs/plugin-react'
import { defineConfig } from 'vitest/config'

// https://vite.dev/config/
export default defineConfig({
  plugins: [react()],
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
