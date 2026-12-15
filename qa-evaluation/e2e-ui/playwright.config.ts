import { defineConfig } from '@playwright/test';

export default defineConfig({
  testDir: './tests',
  timeout: 90_000,
  expect: { timeout: 15_000 },
  fullyParallel: false,
  workers: 1,
  reporter: [
    ['list'],
    ['json', { outputFile: '../results/e2e_playwright_report.json' }],
  ],
  use: {
    baseURL: 'http://127.0.0.1:15173',
    headless: true,
    channel: undefined,
    launchOptions: {
      executablePath: 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
      args: ['--no-sandbox', '--disable-gpu'],
    },
    viewport: { width: 1280, height: 800 },
  },
});
