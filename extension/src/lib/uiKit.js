/**
 * UI 库装配单例:把插件端的 REST/鉴权/用户状态注入 @agenthub-cloud/ui 的桥。
 * 在 sidepanel/main.js 里 pinia 激活后调用一次 initUiBridge();getter 惰性求值,
 * 桥内组件的 computed 能正常追踪 Pinia 响应式(同一 Vue 实例)。
 */
import { configureUiBridge } from '@agenthub-cloud/ui'
import request from '../api/request'
import { getToken } from '../utils/auth'
import {
  getWorkspaceTree, getWorkspaceFile, uploadWorkspaceFile, deleteWorkspaceFile,
  clearWorkspace, workspaceFileDownloadUrl, downloadWorkspaceFileBlob, downloadWorkspaceZipBlob
} from '../api/workspace'
import { saveWorkspaceFileToUserFiles } from '../api/userFile'
import { getKbDocPreview, downloadKbDocument, listKbDoc, listKbOptions } from '../api/kb'
import { getToolResult, getSpecialEvents } from '../api/session'
import { useAuthStore } from '../stores/auth'
import { useChatStore } from '../stores/chat'

export function initUiBridge() {
  configureUiBridge({
    baseURL: import.meta.env.VITE_APP_BASE_API || '/dev-api',
    getToken,
    request,
    getToolResult,
    getSpecialEvents,
    getUser: () => useAuthStore().user,
    getSkills: () => useChatStore().skills || [],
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
      listDoc: listKbDoc,
      listOptions: listKbOptions
    }
  })
}
