import request from '@/utils/request'

// 查询应用模版列表
export function listAppTemplate(query) {
  return request({
    url: '/ai/app-template/list',
    method: 'get',
    params: query
  })
}

// 应用模版详情
export function getAppTemplate(templateId) {
  return request({
    url: '/ai/app-template/' + templateId,
    method: 'get'
  })
}

// 新建模版(multipart:file = zip 包 + 可编辑字段)
// 注意:不要手写 Content-Type: multipart/form-data(缺 boundary 会解析失败),
// request 拦截器对 FormData 会删掉默认的 application/json,交给浏览器自动补 boundary。
export function addAppTemplate(data) {
  return request({
    url: '/ai/app-template',
    method: 'post',
    data: data,
    headers: { repeatSubmit: false },
    timeout: 120000
  })
}

// 编辑可编辑字段(名称/描述/排序/状态/默认/备注;不改包)
export function updateAppTemplate(data) {
  return request({
    url: '/ai/app-template',
    method: 'put',
    data: data,
    headers: { repeatSubmit: false }
  })
}

// 替换模版包(编辑时重新上传 zip;包内编码必须与库内一致)
export function replaceAppTemplatePackage(templateId, data) {
  return request({
    url: '/ai/app-template/' + templateId + '/package',
    method: 'post',
    data: data,
    headers: { repeatSubmit: false },
    timeout: 120000
  })
}

// 启用 / 停用(停用会自动清掉默认标记)
export function changeAppTemplateStatus(templateId, status) {
  return request({
    url: '/ai/app-template/' + templateId + '/status',
    method: 'put',
    params: { status: status },
    headers: { repeatSubmit: false }
  })
}

// 批量删除(磁盘包保留)
export function delAppTemplate(templateIds) {
  return request({
    url: '/ai/app-template/' + templateIds,
    method: 'delete'
  })
}

// 下载模版包(受控,blob)
export function downloadAppTemplate(templateId) {
  return request({
    url: '/ai/app-template/' + templateId + '/download',
    method: 'get',
    responseType: 'blob',
    timeout: 120000
  })
}
