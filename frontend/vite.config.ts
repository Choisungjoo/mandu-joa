import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// Two pages, built into target/classes/static so Spring Boot serves them from the packaged jar:
//   status/index.html → /status/  operator screen (removed before public release)
//   app/index.html    → /app/     user screens (one route per page, src/UserApp.tsx)
// Shared code and styles land once in /assets/. The entry paths are relative to frontend/, where
// npm runs. `npm run dev` proxies the API to a locally running app on :8080.
export default defineConfig({
  plugins: [react()],
  base: '/',
  build: {
    outDir: '../target/classes/static',
    emptyOutDir: true,
    rollupOptions: {
      input: {
        status: './status/index.html',
        app: './app/index.html',
      },
    },
  },
  server: {
    proxy: {
      '/api': 'http://localhost:8080',
    },
  },
});
