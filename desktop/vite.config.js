import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import path from 'path'
import fs from 'fs'

const backend = 'http://localhost:8080'
const proxy = {
  '/dev-api': {
    target: backend,
    changeOrigin: true,
    ws: true,
    rewrite: (p) => p.replace(/^\/dev-api/, ''),
    configure: (proxyReq) => {
      proxyReq.on('error', (err) => {
        if (err?.code === 'EPIPE' || err?.code === 'ECONNRESET' || err?.code === 'ECONNREFUSED') return
      })
    }
  },
  '/ws': {
    target: backend,
    changeOrigin: true,
    ws: true,
    configure: (proxyReq) => {
      proxyReq.on('error', (err) => {
        if (err?.code === 'EPIPE' || err?.code === 'ECONNRESET' || err?.code === 'ECONNREFUSED') return
      })
    }
  }
}

function clientToolsVersion() {
  // 工具定义已收敛到 @agenthub-cloud/chat(desktop 零注册,空清单不声明)。
  // capabilitiesVersion 随 desktop/SDK 版本变化,不再哈希已删除的本地工具文件。
  const pkg = JSON.parse(fs.readFileSync(path.resolve(__dirname, 'package.json'), 'utf8'))
  const sdk = JSON.parse(fs.readFileSync(path.resolve(__dirname, 'node_modules/@agenthub-cloud/chat/package.json'), 'utf8'))
  return pkg.version + '+' + sdk.version
}

export default defineConfig({
  plugins: [vue()],
  define: {
    __CLIENT_TOOLS_VERSION__: JSON.stringify(clientToolsVersion())
  },
  // 生产环境作为站点主入口部署，开发环境同样保持根路径。
  base: '/',
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src')
    }
  },
  server: {
    port: 5175,
    host: true,
    proxy
  },
  preview: {
    port: 5175,
    host: true,
    proxy
  },
  css: {
    preprocessorOptions: {
      scss: {
        silenceDeprecations: ['legacy-js-api']
      }
    }
  }
})
