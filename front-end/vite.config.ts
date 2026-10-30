import { defineConfig, loadEnv } from 'vite';
import vue from '@vitejs/plugin-vue';

export default defineConfig(({ mode }) => ({
  plugins: [vue()],
  build: {
    rollupOptions: {
      input: 'index.html'
    }
  },
  server: {
    port: 5173,
    proxy: {
      '/api': process.env.VITE_API_TARGET || loadEnv(mode, process.cwd()).VITE_API_TARGET || 'http://localhost:8080'
    }
  }
}));
