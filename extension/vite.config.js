import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { crx } from '@crxjs/vite-plugin'
import path from 'path'
import fs from 'fs'
import crypto from 'crypto'
import manifest from './manifest.json'

function clientToolsVersion() {
  // 工具机制已收敛到 @agenthub-cloud/chat,真正的工具定义在 browserTools.js。
  // capabilitiesVersion = 版本前缀(vite 注入) + SDK 运行时对清单快照的哈希,
  // 这里哈希 browserTools.js 使定义变更仍会带动前缀变化。
  const pkg = JSON.parse(fs.readFileSync(path.resolve(__dirname, 'package.json'), 'utf8'))
  const src = fs.readFileSync(path.resolve(__dirname, 'src/tools/browserTools.js'), 'utf8')
  const hash = crypto.createHash('sha256').update(src).digest('hex').slice(0, 8)
  return pkg.version + '+' + hash
}

export default defineConfig({
  plugins: [vue(), crx({ manifest })],
  define: {
    __CLIENT_TOOLS_VERSION__: JSON.stringify(clientToolsVersion())
  },
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src')
    }
  },
  css: {
    preprocessorOptions: {
      scss: {
        silenceDeprecations: ['legacy-js-api']
      }
    }
  }
})
