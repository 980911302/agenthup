/**
 * UI 库装配单例:把管理端的 REST/鉴权/用户状态注入 @agenthub-cloud/ui 的桥。
 * 在 main.js 里 pinia 激活后调用一次 initUiBridge();getter 惰性求值。
 */
import { configureUiBridge } from '@agenthub-cloud/ui'
import { shallowRef } from 'vue'
import request from '@/utils/request'
import { getToken } from '@/utils/auth'
import {
  getWorkspaceTree, getWorkspaceFile, uploadWorkspaceFile, deleteWorkspaceFile,
  clearWorkspace, workspaceFileDownloadUrl, workspaceZipDownloadUrl
} from '@/api/ai/workspace'
// saveWorkspaceFileToUserFiles 在 uiKit 内复刻(ruoyi 的 userFile api 是管理端四件,无工作区收集端点)
import { getKbDocPreview, downloadKbDocument, listKbDoc } from '@/api/ai/kb'
import { getToolResult, getSpecialEvents } from '@/api/ai/session'
import useUserStore from '@/store/modules/user'

// ChatMessage 通过桥把历史轮次的 skillIds 映射为技能名称。保持为 ref，
// 聊天页异步加载选项后，已经渲染的历史消息也会立即补上技能标签。
const uiSkillOptions = shallowRef([])

export function setUiSkillOptions(skills) {
  uiSkillOptions.value = Array.isArray(skills) ? skills : []
}

/** blob 下载(桌面版等价复刻:请求 blob 后触发浏览器另存)。ruoyi 的 api 层没有这对函数。 */
async function downloadWorkspaceFileBlob(sessionId, path, filename, projectId) {
  const res = await request({
    url: '/ai/chat/workspace/' + sessionId + '/download',
    method: 'get',
    params: projectId != null ? { path, projectId } : { path },
    responseType: 'blob'
  })
  const blob = new Blob([res])
  const url = window.URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename || String(path).split('/').pop() || 'file'
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  window.URL.revokeObjectURL(url)
}

async function downloadWorkspaceZipBlob(sessionId, path, filename, projectId) {
  const res = await request({
    url: '/ai/chat/workspace/' + sessionId + '/download-zip',
    method: 'get',
    params: {
      ...(path ? { path } : {}),
      ...(projectId != null ? { projectId } : {})
    },
    responseType: 'blob'
  })
  const blob = new Blob([res])
  const url = window.URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename || 'workspace.zip'
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  window.URL.revokeObjectURL(url)
}

/** 工作区文件收进个人文件空间(桌面版等价复刻)。 */
async function saveWorkspaceFileToUserFiles(sessionId, path, projectId) {
  return request({
    url: '/ai/files/save-from-workspace',
    method: 'post',
    data: { sessionId, path, projectId }
  })
}

export function initUiBridge() {
  configureUiBridge({
    baseURL: import.meta.env.VITE_APP_BASE_API || '/dev-api',
    getToken,
    request,
    getToolResult,
    getSpecialEvents,
    getUser: () => useUserStore(),
    getSkills: () => uiSkillOptions.value,
    workspace: {
      getTree: getWorkspaceTree,
      getFile: getWorkspaceFile,
      upload: uploadWorkspaceFile,
      deleteFile: deleteWorkspaceFile,
      clear: clearWorkspace,
      downloadUrl: workspaceFileDownloadUrl,
      downloadBlob: downloadWorkspaceFileBlob,
      downloadZipBlob: downloadWorkspaceZipBlob
    },
    userFile: { saveFromWorkspace: saveWorkspaceFileToUserFiles },
    kb: {
      getDocPreview: getKbDocPreview,
      downloadDocument: downloadKbDocument,
      listDoc: listKbDoc
      // listOptions 不配:ruoyi 页面持有 KB 清单(kbs prop 双归属模式),内部拉取模式用不到
    }
  })
}
