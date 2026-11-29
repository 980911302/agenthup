import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import path from 'path'
import fs from 'fs'

const backend = process.env.BACKEND_ORIGIN || 'http://localhost:8080'
/**
 * 云电脑节点(cloudbox-server):右侧「云电脑」面板经这个代理取实时画面。
 *
 * 为什么走代理而不是让页面直连:开发态页面在 5173、云节点在 8091,跨源要 CORS,
 * 且地址会写死在前端代码里;代理之后同源,换节点只改这一行(或用 CLOUDBOX_ORIGIN 覆盖)。
 * 打包态若要直连,设 VITE_CLOUDBOX_BASE=http://<节点>:8091(云节点已开 CORS)。
 */
const cloudbox = process.env.CLOUDBOX_ORIGIN || 'http://10.72.121.4:8091'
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
  '/cloudbox/live': {
    target: cloudbox,
    changeOrigin: true,
    rewrite: (p) => p.replace(/^\/cloudbox/, ''),
    // 两个都是「空闲」超时(http-proxy 用 socket.setTimeout:没有字节进出才计时),不是总时长:
    // 实时流 /live/stream 是长连接,云节点在画面静止时每 10 秒补发一帧(stream-keep-alive-seconds),
    // 所以 30s 不会掐断活着的流;流真卡住时它反而是兜底 —— 断开后面板会自己重连或退回轮询。
    // 调大保活间隔时,这里必须跟着放宽。
    timeout: 30000,
    proxyTimeout: 30000,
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
