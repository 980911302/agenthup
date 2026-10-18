import request from './request'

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

// 重新构建:在应用工作区执行 sh check.sh build(同步等,十几到三十秒)
// 构建失败不是 HTTP 错误 —— data.success=false + data.log 里是脚本输出
export function buildApp(appId) {
  return request({
    url: '/ai/app/' + appId + '/build',
    method: 'post',
    headers: { repeatSubmit: false },
    timeout: 200000
  })
}

// 发布状态(未发布返回 data=null;顺带返回服务端配置的域名后缀)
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

/**
 * 应用数据表清单(只读,仅归属人)。
 *
 * <p>返回 `{ enabled, tables: [{ name, rowCount, columns: [{ name, type, nullable, defaultValue }] }] }`。
 * `enabled=false` 表示这套部署没接应用数据层,面板据此显示提示而不是报错。
 */
export function listAppDataTables(appId) {
  return request({ url: '/ai/app/' + appId + '/data/tables', method: 'get' })
}

/** 一页行数据(limit 上限 200) */
export function listAppDataRows(appId, table, params) {
  return request({
    url: '/ai/app/' + appId + '/data/tables/' + encodeURIComponent(table) + '/rows',
    method: 'get',
    params
  })
}

/**
 * 应用「更多 → 分析」数据:访问(今日/近 N 天)+ 助手用量(按 runtime agent 聚合)。
 *
 * <p>访问数据来自页面请求经过后端时的计数(Redis),助手用量来自 ai_llm_call 的既有计量。
 */
export function getAppStats(appId, params) {
  return request({ url: '/ai/app/' + appId + '/stats', method: 'get', params })
}

/** 应用源码树(只读,跳过 node_modules/dist) */
export function listAppFiles(appId) {
  return request({ url: '/ai/app/' + appId + '/files', method: 'get' })
}

/** 读单个源码文件(文本 ≤200KB;二进制只回大小) */
export function readAppFile(appId, path) {
  return request({
    url: '/ai/app/' + appId + '/files/content',
    method: 'get',
    params: { path }
  })
}
