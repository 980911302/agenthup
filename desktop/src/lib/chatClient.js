/** 协议装配单例:环境耦合(http/token/baseUrl)的唯一收口,全 app 共享一个 client。 */
import { createChatClient, createClientToolRegistry, defaultWsUrlBuilder } from '@agenthub-cloud/chat'
import request from '../api/request'
import { getToken } from '../utils/auth'
import { toast } from '@agenthub-cloud/ui'

export const client = createChatClient({
  http: request,
  tokenProvider: () => getToken(),
  baseUrl: import.meta.env.VITE_APP_BASE_API || '/dev-api',
  // SDK 默认 wsUrlBuilder 不传当前页面 origin,base 又是相对路径(/dev-api、/prod-api),
  // 会拼成 ws://localhost/... 永远连不上 → 没有流式、全部输出完才显示。
  // 这里必须用 window.location.origin 把 WS 指回当前站点(dev 经 Vite /dev-api 代理)。
  wsUrlBuilder: ticket => defaultWsUrlBuilder(
    import.meta.env.VITE_APP_BASE_API || '/dev-api',
    ticket,
    globalThis.location?.origin || 'http://localhost'
  )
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
