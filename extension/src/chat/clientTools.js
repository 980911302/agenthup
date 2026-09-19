/**
 * 渠道工具装配:registry 收敛到 @agenthub-cloud/chat,本文件只做端侧装配与转发。
 * browserTools.js 的 import 路径保持不变;工具定义在 src/tools/browserTools.js(23 个)。
 */
/* global __CLIENT_TOOLS_VERSION__ */
import { createClientToolRegistry } from '@agenthub-cloud/chat'
import { client } from '../lib/chatClient'
import { toast } from '../utils/confirm'

export const clientTools = createClientToolRegistry({
  rpc: client.rpc,
  version: typeof __CLIENT_TOOLS_VERSION__ !== 'undefined' ? __CLIENT_TOOLS_VERSION__ : '0',
  clientType: 'browser_ext',
  onNotice: message => toast(message)
})

// —— 首轮声明诊断(排查「新会话首轮没有浏览器工具」,定位后可删,2026-09-19)——
// 在 declarePayloadFor / declare 两个边界打点:首轮捎带发没发、兜底声明成没成,
// 侧边栏控制台里搜 [agenthub-declare] 即可分层。
const __trace = (msg, extra) => console.info('[agenthub-declare] ' + msg, extra ?? '')
export const clientToolsTraced = {
  ...clientTools,
  declarePayloadFor: (sessionId) => {
    const payload = clientTools.declarePayloadFor(sessionId)
    __trace('首轮捎带判定 sessionId=' + sessionId, payload
      ? `✓ 捎带 ${payload.clientTools.length} 个工具 ver=${payload.capabilitiesVersion}`
      : '✗ null —— 会话已声明过 / 注册快照为空 / sessionId 为空')
    return payload
  },
  declare: async (sessionId) => {
    const res = await clientTools.declare(sessionId)
    __trace('兜底声明(RPC) sessionId=' + sessionId, res ? '✓ 成功' : '✗ null(失败原因看上一条 console.warn)')
    return res
  }
}

export const defineClientTool = clientTools.defineClientTool
export const snapshot = clientTools.snapshot
export const declarePayloadFor = clientTools.declarePayloadFor
export const markDeclared = clientTools.markDeclared
export const declare = clientToolsTraced.declare
export const handleToolCallRequest = clientTools.handleToolCallRequest
export const resetForTest = clientTools.resetForTest

if (typeof window !== 'undefined') {
  window.defineClientTool = defineClientTool
}
