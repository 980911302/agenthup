import request from '@/utils/request'

// 我的应用列表
export function listApp(query) {
  return request({
    url: '/ai/app/list',
    method: 'get',
    params: query
  })
}

// 当前会话(或其所属项目)绑定的应用;未绑定返回 data=null
export function getAppBySession(sessionId) {
  return request({
    url: '/ai/app/by-session/' + sessionId,
    method: 'get'
  })
}

// 打开应用:返回数据令牌、数据面地址与预览入口(入口票据 10 分钟,到期重新调用)
export function openApp(appId) {
  return request({
    url: '/ai/app/' + appId + '/open',
    method: 'post',
    headers: { repeatSubmit: false }
  })
}
