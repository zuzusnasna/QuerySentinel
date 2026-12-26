import { mergeConfig } from 'vite'
import base from '../vite.config.js'

// 켜 둔 개발 서버(5173, 8081)와 겹치지 않는 포트를 쓴다
export default mergeConfig(base, {
  server: { port: 5174, strictPort: true, proxy: { '/api': 'http://localhost:8091' } },
})
