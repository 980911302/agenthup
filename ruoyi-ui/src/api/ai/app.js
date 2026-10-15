import request from '@/utils/request'

// 我的应用列表
export function listApp(query) {
  return request({
    url: '/ai/app/list',
    method: 'get',
    params: query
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
