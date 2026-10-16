/**
 * 桌面端渠道工具(前端工具)。
 *
 * <p>注册/声明/回传全在 @agenthub-cloud/chat 的 clientTools 注册表里,本文件只提供
 * desktop 自己的工具定义与执行体(对照 extension/src/tools/browserTools.js)。
 *
 * <p>两条口径:
 * - **appId 不接受模型传参**:与 appData.* 一致,由服务端按会话/项目解析绑定(见 docs/应用模块.md §4);
 * - 执行体不直接持有面板:只投递一次「开预览」请求,由 ChatView 决定怎么展示
 *   (工具在 SDK 注册表里跑,拿不到组件实例)。
 */
import { ref } from 'vue'
import { getAppBySession } from '../api/app'

/** 界面侧的「打开应用预览」请求计数:ChatView watch 它,收到就展开右侧面板。 */
export const appPreviewRequest = ref(0)

export function registerDesktopTools(clientTools) {
  clientTools.defineClientTool({
    name: 'openAppPreview',
    description: '在右侧预览面板打开当前会话(或项目)绑定应用的页面。'
      + '用户想看应用做成什么样、或刚改完应用代码要验证效果时调用;会话还没绑定应用时会失败。',
    parameters: { type: 'object', properties: {} }
  }, async (args, context) => {
    const sessionId = context?.sessionId
    if (!sessionId) throw new Error('当前没有会话,无法预览应用')
    const res = await getAppBySession(sessionId)
    const app = res?.data || null
    if (!app) throw new Error('当前会话还没有绑定应用:先在对话里让智能体创建应用,再预览')
    appPreviewRequest.value += 1
    return '已在右侧打开「' + (app.appName || ('应用 #' + app.appId)) + '」的应用预览面板。'
  })
}
