// nexxo-fp: 86da099d
import { defineConfig, devices } from '@playwright/test'

export default defineConfig({
  testDir: '.',
  // The app under test must already be running.
  use: {
    baseURL: process.env.BASE_URL ?? 'http://localhost:8080',
    trace: 'retain-on-failure',
  },
  projects: [{ name: 'chromium', use: devices['Desktop Chrome'] }],
})
