/** 协议装配单例:环境耦合(http/token/baseUrl)的唯一收口,全 app 共享一个 client。 */
import { createChatClient, createClientToolRegistry, defaultWsUrlBuilder } from '@agenthub-cloud/chat'
import request from '../api/request'
import { getToken } from '../utils/auth'
import { toast } from '@agenthub-cloud/ui'
import { registerDesktopTools } from '../tools/appTools'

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
 * desktop 只注册「界面类」工具(openAppPreview 等,见 src/tools/appTools.js):
 * 声明是整表替换,所以本端不在会话里塞数据类工具,避免和别的端(浏览器插件)抢清单。
 */
export const clientTools = createClientToolRegistry({
  rpc: client.rpc,
  version: typeof __CLIENT_TOOLS_VERSION__ !== 'undefined' ? __CLIENT_TOOLS_VERSION__ : '0',
  clientType: 'desktop',
  onNotice: message => toast(message)
})

registerDesktopTools(clientTools)
