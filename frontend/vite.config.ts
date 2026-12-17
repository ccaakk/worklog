import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

const target = process.env.WORKLOG_API_URL || 'http://127.0.0.1:8787';
const proxy = { '/api': { target } };

export default defineConfig({
  plugins: [react()],
  server: { host: '127.0.0.1', port: 5173, proxy },
  preview: { host: '127.0.0.1', port: 5173, proxy },
  build: { outDir: 'dist', emptyOutDir: true },
});
