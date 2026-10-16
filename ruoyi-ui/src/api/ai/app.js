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

// 发布状态(未发布返回 data=null)
export function getAppPublish(appId) {
  return request({
    url: '/ai/app/' + appId + '/publish',
    method: 'get'
  })
}

// 发布到公网域名:domain 只填前缀(如 my-notes),完整域名由平台拼固定后缀
export function publishApp(appId, domain) {
  return request({
    url: '/ai/app/' + appId + '/publish',
    method: 'post',
    data: { domain },
    headers: { repeatSubmit: false },
    timeout: 60000
  })
}

// 下线:删发布台账与发布目录,域名随之释放
export function unpublishApp(appId) {
  return request({
    url: '/ai/app/' + appId + '/unpublish',
    method: 'post',
    headers: { repeatSubmit: false }
  })
}
