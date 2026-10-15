import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// base './':应用部署在子路径下,产物资源必须走相对路径
export default defineConfig({
  base: './',
  plugins: [react()],
  build: {
    sourcemap: false,
  },
})
