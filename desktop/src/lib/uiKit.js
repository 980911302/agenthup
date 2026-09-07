/**
 * UI 库装配单例:把桌面端的 REST/鉴权/用户状态注入 @agenthub-cloud/ui 的桥。
 * 在 main.js 里 pinia 激活后调用一次 initUiBridge();getter 全部惰性求值,
 * 桥内组件的 computed 能正常追踪 Pinia 响应式(同一 Vue 实例)。
 */
import { configureUiBridge } from '@agenthub-cloud/ui'
import request from '../api/request'
import { getToken } from '../utils/auth'
import { client } from './chatClient'
import {
  getWorkspaceTree, getWorkspaceFile, uploadWorkspaceFile, deleteWorkspaceFile,
  clearWorkspace, workspaceFileDownloadUrl, downloadWorkspaceFileBlob, downloadWorkspaceZipBlob
} from '../api/workspace'
import { getToolResult, getSpecialEvents } from '../api/session'
import { useAuthStore } from '../stores/auth'
import { useChatStore } from '../stores/chat'

function saveBlob(blob, filename) {
  const url = window.URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  document.body.appendChild(link)
  link.click()
  link.remove()
  window.URL.revokeObjectURL(url)
}

async function downloadUserFile(fileId, filename) {
  saveBlob(await client.files.download(fileId), filename || 'file')
}

async function downloadKnowledgeDocument(kbId, docId, filename) {
  saveBlob(await client.knowledgeBases.downloadDocument(kbId, docId), filename || 'document')
}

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
    userFile: {
      saveFromWorkspace: client.files.saveFromWorkspace,
      list: client.files.list,
      quota: client.files.quota,
      upload: client.files.upload,
      rename: client.files.rename,
      remove: client.files.remove,
      previewUrl: client.files.previewUrl,
      readText: client.files.readText,
      downloadToDevice: downloadUserFile
    },
    kb: {
      getDocPreview: client.knowledgeBases.previewDocument,
      downloadDocument: client.knowledgeBases.downloadDocument,
      listDoc: client.knowledgeBases.listDocuments,
      listOptions: client.knowledgeBases.options,
      desktop: client.knowledgeBases.desktop,
      create: client.knowledgeBases.create,
      update: client.knowledgeBases.update,
      remove: client.knowledgeBases.remove,
      getDocument: client.knowledgeBases.getDocument,
      subscribeDocumentEvents: client.knowledgeBases.subscribeDocumentEvents,
      uploadDocument: client.knowledgeBases.uploadDocument,
      reprocessDocument: client.knowledgeBases.reprocessDocument,
      renameDocument: client.knowledgeBases.renameDocument,
      removeDocuments: client.knowledgeBases.removeDocuments,
      graphDocuments: client.knowledgeBases.graphDocuments,
      exploreGraph: client.knowledgeBases.exploreGraph,
      graphEntity: client.knowledgeBases.graphEntity,
      graphRelation: client.knowledgeBases.graphRelation,
      downloadToDevice: downloadKnowledgeDocument
    },
    resources: {
      desktop: client.resources.desktop,
      get: client.resources.get,
      create: client.resources.create,
      update: client.resources.update,
      remove: client.resources.remove,
      listFiles: client.resources.listFiles,
      uploadFile: client.resources.uploadFile,
      removeFile: client.resources.removeFile
    }
  })
}
