import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'
import { viteSingleFile } from 'vite-plugin-singlefile'

export default defineConfig(({ mode }) => ({
  plugins: [
    react(),
    tailwindcss(),
    ...(mode === 'single' ? [viteSingleFile()] : []),
  ],
  server: {
    port: 5173,
  },
  build: mode === 'single' ? { outDir: 'dist-single' } : {},
}))