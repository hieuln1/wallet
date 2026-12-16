// nexxo-fp: 7f4e0412
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

export default defineConfig({
  plugins: [react()],
  // In development, run the API on 8080 with WALLET_ORIGIN=http://localhost:5173.
  server: { proxy: { '/api': 'http://localhost:8080' } },
})
