/**
 * 渠道工具装配:registry 收敛到 @agenthub-cloud/chat,本文件只做端侧装配与转发。
 * browserTools.js 的 import 路径保持不变;工具定义在 src/tools/browserTools.js(15 个)。
 */
/* global __CLIENT_TOOLS_VERSION__ */
import { createClientToolRegistry } from '@agenthub-cloud/chat'
import { client } from '../lib/chatClient'
import { toast } from '@agenthub-cloud/ui'

export const clientTools = createClientToolRegistry({
  rpc: client.rpc,
  version: typeof __CLIENT_TOOLS_VERSION__ !== 'undefined' ? __CLIENT_TOOLS_VERSION__ : '0',
  clientType: 'browser_ext',
  onNotice: message => toast(message)
})

export const defineClientTool = clientTools.defineClientTool
export const snapshot = clientTools.snapshot
export const declarePayloadFor = clientTools.declarePayloadFor
export const markDeclared = clientTools.markDeclared
export const declare = clientTools.declare
export const handleToolCallRequest = clientTools.handleToolCallRequest
export const resetForTest = clientTools.resetForTest

if (typeof window !== 'undefined') {
  window.defineClientTool = defineClientTool
}
