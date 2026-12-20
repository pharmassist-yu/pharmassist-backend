// SCRUM-151 / P-37d browser journeys. Defaults to the staging web build; override with
//   WEB_BASE_URL=https://localhost:8443  (local auth proxy, see the client repo docs/local-auth-proxy.md)
// PW_CHROMIUM_PATH points at an existing Chromium binary, PW_PROXY at an HTTP proxy (both optional).
// WEB_IGNORE_HTTPS_ERRORS=1 for a proxy that re-signs TLS or the local self-signed proxy.
import { defineConfig, devices } from '@playwright/test';

export default defineConfig({
  testDir: './tests',
  timeout: 180_000, // the first request after idle wakes the Render Free service
  expect: { timeout: 30_000 },
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: [['list'], ['json', { outputFile: 'results/results.json' }]],
  outputDir: 'results/artifacts',
  use: {
    baseURL: process.env.WEB_BASE_URL ?? 'https://pharmassist-web-staging.vercel.app',
    ignoreHTTPSErrors: Boolean(process.env.WEB_IGNORE_HTTPS_ERRORS),
    locale: 'tr-TR',
    trace: 'off',
    launchOptions: {
      ...(process.env.PW_CHROMIUM_PATH ? { executablePath: process.env.PW_CHROMIUM_PATH } : {}),
      ...(process.env.PW_PROXY ? { proxy: { server: process.env.PW_PROXY } } : {}), // only needed behind a proxy
    },
  },
  projects: [
    { name: 'desktop', use: { ...devices['Desktop Chrome'], viewport: { width: 1280, height: 800 } } },
    { name: 'narrow', use: { ...devices['Desktop Chrome'], viewport: { width: 390, height: 844 } }, grep: /@narrow/ },
  ],
});
