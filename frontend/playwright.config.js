import { defineConfig } from '@playwright/test'

const gradle = process.platform === 'win32' ? '.\\gradlew.bat' : 'sh gradlew'

// Docker가 켜져 있어야 한다. 백엔드는 임시 MySQL 컨테이너와 함께 뜨고, 끝나면 함께 사라진다.
export default defineConfig({
  testDir: './e2e',
  testMatch: '**/*.e2e.js',
  // 서버 하나와 DB를 함께 쓰므로 파일 이름 순서대로 하나씩 돌린다
  workers: 1,
  timeout: 180_000,
  expect: { timeout: 30_000 },
  use: {
    baseURL: 'http://localhost:5174',
    actionTimeout: 30_000,
    // 브라우저를 따로 받지 않고 설치된 Chrome을 쓴다
    channel: process.env.QS_E2E_CHANNEL ?? 'chrome',
    trace: 'retain-on-failure',
  },
  webServer: [
    {
      command: `${gradle} -I ../frontend/e2e/backend.init.gradle bootTestRun --console=plain`,
      cwd: '../backend',
      url: 'http://localhost:8091/actuator/health',
      timeout: 600_000,
      stdout: 'pipe',
    },
    { command: 'npx vite --config e2e/vite.config.js', url: 'http://localhost:5174' },
  ],
})
