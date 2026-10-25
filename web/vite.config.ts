import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';
import { readFileSync } from 'node:fs';

const certPath = process.env.TAXIDO_DEV_HTTPS_CERT;
const keyPath = process.env.TAXIDO_DEV_HTTPS_KEY;
if (Boolean(certPath) !== Boolean(keyPath)) throw new Error('Local HTTPS requires both certificate and key paths.');
const https = certPath && keyPath ? { cert: readFileSync(certPath), key: readFileSync(keyPath) } : undefined;

export default defineConfig({
  plugins: [react()],
  server: {
    https,
    host: '127.0.0.1',
    port: 5173,
    strictPort: true,
    proxy: { '/api': { target: 'http://127.0.0.1:8081' } },
  },
  preview: { host: '127.0.0.1', port: 4173, strictPort: true },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    include: ['src/**/*.test.{ts,tsx}'],
    clearMocks: true,
    restoreMocks: true,
  },
});
