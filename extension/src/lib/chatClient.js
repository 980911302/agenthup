/** 协议装配单例:环境耦合(http/token/baseUrl)的唯一收口,全 app 共享一个 client。 */
import { createChatClient } from '@agenthub-cloud/chat'
import request from '../api/request'
import { getToken } from '../utils/auth'

export const client = createChatClient({
  http: request,
  tokenProvider: () => getToken(),
  baseUrl: import.meta.env.VITE_APP_BASE_API || '/dev-api'
})
