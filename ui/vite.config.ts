import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { apiProxy, apiProxySettingsFromEnvironment } from './dev-server/apiProxy.ts';

export default defineConfig({
  plugins: [react(), apiProxy(apiProxySettingsFromEnvironment(process.env))],
  server: {
    // Loopback only: the dev server holds an API token, so nobody else on the network may reach it.
    host: 'localhost',
    port: 5173,
    strictPort: true,
  },
});
