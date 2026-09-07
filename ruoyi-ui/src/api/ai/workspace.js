import request from '@/utils/request'

// 查询会话工作区目录树
export function getWorkspaceTree(sessionId, projectId) {
  return request({
    url: '/ai/chat/workspace/' + sessionId + '/tree',
    method: 'get',
    params: projectId != null ? { projectId } : {}
  })
}

// 读取工作区内单个文本文件
export function getWorkspaceFile(sessionId, path, projectId) {
  return request({
    url: '/ai/chat/workspace/' + sessionId + '/file',
    method: 'get',
    params: projectId != null ? { path, projectId } : { path }
  })
}

/**
 * 上传文件到会话工作区的 uploads/ 目录。
 * 返回 { name, path, mime, size }，path 可直接作为 readFile 的入参。
 */
export function uploadWorkspaceFile(sessionId, file, onProgress, projectId, source = 'user') {
  const data = new FormData()
  data.append('file', file)
  data.append('source', source)
  if (projectId != null) data.append('projectId', String(projectId))
  return request({
    url: '/ai/chat/workspace/' + sessionId + '/upload',
    method: 'post',
    data,
    // Content-Type 由 request 拦截器对 FormData 自动处理（含 boundary）
    headers: { repeatSubmit: false },
    timeout: 120000,
    onUploadProgress(e) {
      if (onProgress && e.total) onProgress(Math.round((e.loaded * 100) / e.total))
    }
  })
}

// 删除工作区内单个文件或目录
export function deleteWorkspaceFile(sessionId, path, projectId) {
  return request({
    url: '/ai/chat/workspace/' + sessionId + '/file',
    method: 'delete',
    params: projectId != null ? { path, projectId } : { path }
  })
}

// 清空会话工作区
export function clearWorkspace(sessionId, projectId) {
  return request({
    url: '/ai/chat/workspace/' + sessionId,
    method: 'delete',
    params: projectId != null ? { projectId } : {}
  })
}

/** 单文件下载地址(交给 $download.zip / axios blob 用，需带 token) */
export function workspaceFileDownloadUrl(sessionId, path, projectId) {
  const project = projectId != null ? '&projectId=' + encodeURIComponent(projectId) : ''
  return '/ai/chat/workspace/' + sessionId + '/download?path=' + encodeURIComponent(path) + project
}

/** 目录打包下载地址，path 为空表示整个工作区 */
export function workspaceZipDownloadUrl(sessionId, path, projectId) {
  const base = '/ai/chat/workspace/' + sessionId + '/download-zip'
  const params = new URLSearchParams()
  if (path) params.set('path', path)
  if (projectId != null) params.set('projectId', projectId)
  const query = params.toString()
  return query ? base + '?' + query : base
}
