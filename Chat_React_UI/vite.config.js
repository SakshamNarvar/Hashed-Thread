import { defineConfig } from 'vite';

const backend = process.env.CHAT_BACKEND_URL ?? 'http://127.0.0.1:9000';

export default defineConfig({
  server: {
    host: '127.0.0.1',
    proxy: {
      '/api/profiles': { target: backend },
      '/api/messages': { target: backend },
      '/chat': {
        target: backend,
        ws: true,
      },
    },
  },
});
