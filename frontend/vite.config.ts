import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
const to = process.env.API_URL ?? 'http://localhost:8070'
const proxy = { '/api': to, '/ws': { target: to.replace('http', 'ws'), ws: true, changeOrigin: true, rewriteWsOrigin: true } }
export default defineConfig({ plugins: [react()], server: { proxy }, preview: { proxy }, build: { target: 'es2022', chunkSizeWarningLimit: 1500 } })
