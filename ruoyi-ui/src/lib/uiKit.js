/**
 * UI 库装配单例:把管理端的 REST/鉴权/用户状态注入 @agenthub-cloud/ui 的桥。
 * 在 main.js 里 pinia 激活后调用一次 initUiBridge();getter 惰性求值。
 */
import { configureUiBridge } from '@agenthub-cloud/ui'
import request from '@/utils/request'
import { getToken } from '@/utils/auth'
import {
  getWorkspaceTree, getWorkspaceFile, uploadWorkspaceFile, deleteWorkspaceFile,
  clearWorkspace, workspaceFileDownloadUrl, downloadWorkspaceFileBlob, downloadWorkspaceZipBlob
} from '@/api/ai/workspace'
import { saveWorkspaceFileToUserFiles } from '@/api/ai/userFile'
import { getKbDocPreview, downloadKbDocument, listKbDoc, listKbOptions } from '@/api/ai/kb'
import { getToolResult, getSpecialEvents } from '@/api/ai/session'
import { useUserStore } from '@/store/modules/user'

export function initUiBridge() {
  configureUiBridge({
    baseURL: import.meta.env.VITE_APP_BASE_API || '/dev-api',
    getToken,
    request,
    getToolResult,
    getSpecialEvents,
    getUser: () => useUserStore(),
    getSkills: () => [],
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
