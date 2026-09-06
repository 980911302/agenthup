/** 协议装配单例:环境耦合(http/token/baseUrl)的唯一收口,全 app 共享一个 client。 */
import { createChatClient, createClientToolRegistry } from '@agenthub-cloud/chat'
import request from '../api/request'
import { getToken } from '../utils/auth'
import { toast } from '@agenthub-cloud/ui'

export const client = createChatClient({
  http: request,
  tokenProvider: () => getToken(),
  baseUrl: import.meta.env.VITE_APP_BASE_API || '/dev-api'
})

/* global __CLIENT_TOOLS_VERSION__ */
/**
 * 渠道工具注册表(SDK ClientToolRegistry 形状,供 useChatRun/engine 注入)。
 * desktop 不注册任何客户端工具;SDK 空清单不声明,不会洗掉别的端写的会话清单。
 */
export const clientTools = createClientToolRegistry({
  rpc: client.rpc,
  version: typeof __CLIENT_TOOLS_VERSION__ !== 'undefined' ? __CLIENT_TOOLS_VERSION__ : '0',
  clientType: 'desktop',
  onNotice: message => toast(message)
})
