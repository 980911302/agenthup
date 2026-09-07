import request from '@/utils/request'

// 当前用户已经拥有、可在本轮对话中 @ 的私有技能
export function listSkillOptions() {
  return request({
    url: '/ai/skill/options',
    method: 'get'
  })
}

// 查询技能列表
export function listSkill(query) {
  return request({
    url: '/ai/skill/list',
    method: 'get',
    params: query
  })
}

// 查询技能详细
export function getSkill(skillId) {
  return request({
    url: '/ai/skill/' + skillId,
    method: 'get'
  })
}

// 新增技能
export function addSkill(data) {
  return request({
    url: '/ai/skill',
    method: 'post',
    data: data
  })
}

// 修改技能
export function updateSkill(data) {
  return request({
    url: '/ai/skill',
    method: 'put',
    data: data
  })
}

// 删除技能
export function delSkill(skillIds) {
  return request({
    url: '/ai/skill/' + skillIds,
    method: 'delete'
  })
}
