/** chat 域 REST 转发层:实现已收敛到 @agenthub-cloud/chat 的 client.rest(clearSession 为 ruoyi 特有端点,保留本地)。 */
import request from '@/utils/request'
import { client } from '@/lib/chatClient'

export function clearSession(sessionId) {
  return request({
    url: '/ai/chat/session/' + sessionId + '/memory',
    method: 'delete'
  })
}

export const createChatRun = client.rest.createChatRun
export const getChatRun = client.rest.getChatRun
export const getChatRunState = client.rest.getChatRunState
export const getActiveChatRun = client.rest.getActiveChatRun
export const getLatestChatRun = client.rest.getLatestChatRun
export const cancelChatRun = client.rest.cancelChatRun
export const confirmChatTool = client.rest.confirmChatTool
export const createChatWebSocketTicket = client.rest.createChatWebSocketTicket
export const getContextUsage = client.rest.getContextUsage
export const rollbackLastTurn = client.rest.rollbackLastTurn
