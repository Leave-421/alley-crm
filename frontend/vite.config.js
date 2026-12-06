import { fileURLToPath, URL } from 'node:url';
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { msw } from 'msw/vite';

// 개발 서버(:5173)가 /api 요청을 Spring(:8080)으로 넘긴다.
// 브라우저 입장에서는 출처가 localhost:5173 하나라서 세션 쿠키 · XSRF-TOKEN 쿠키가 그대로 붙는다.
// changeOrigin을 켜지 않는다: 백엔드가 쓰기 요청의 Origin을 APP_ORIGIN(http://localhost:5173)과 비교한다.
const API_TARGET = 'http://localhost:8080';
const apiProxy = { '/api': { target: API_TARGET, changeOrigin: false } };

export default defineConfig(({ mode }) => ({
  plugins: [
    react(),
    // 목 모드(`npm run dev:mock`)에서만 MSW 워커 스크립트를 내준다. 다른 빌드에는 넣지 않는다.
    mode === 'mock' && msw({ mode: 'worker-only' }),
  ].filter(Boolean),
  resolve: {
    alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) },
    // 목 모드의 의존성 사전 번들이 react-router 묶음 안에 React를 한 벌 더 넣어 화면이 비던 것을 막는다(#567)
    dedupe: ['react', 'react-dom'],
  },
  server: {
    port: 5173,
    strictPort: true, // 포트가 바뀌면 APP_ORIGIN과 어긋나므로 다른 포트로 넘어가지 않는다
    proxy: apiProxy,
  },
  preview: {
    port: 5173,
    strictPort: true,
    proxy: apiProxy,
  },
}));
