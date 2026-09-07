import request from '@/utils/request'

export function listProject(query) {
  return request({ url: '/ai/project/list', method: 'get', params: query })
}

export function getProject(projectId) {
  return request({ url: '/ai/project/' + projectId, method: 'get' })
}

export function createProject(data) {
  return request({ url: '/ai/project', method: 'post', data })
}

export function updateProject(projectId, data) {
  return request({ url: '/ai/project/' + projectId, method: 'put', data })
}

export function deleteProject(projectId) {
  return request({ url: '/ai/project/' + projectId, method: 'delete' })
}
