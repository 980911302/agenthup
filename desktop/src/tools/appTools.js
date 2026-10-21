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
import { hasAppPage } from '../lib/appPageBridge'
import { captureAppPage } from './appPageTools'

/** 界面侧的「打开应用预览」请求计数:ChatView watch 它,收到就展开右侧面板。 */
export const appPreviewRequest = ref(0)

/** 预览面板的 caller 在 iframe load 后才绑定;工具紧接着 openAppPreview 调用时给它一点等待。 */
async function waitForAppPage(timeoutMs = 5000) {
  const deadline = Date.now() + timeoutMs
  while (!hasAppPage()) {
    if (Date.now() >= deadline) {
      throw new Error('应用预览还没就绪:先调用 openAppPreview 打开右侧预览面板,等页面出来后再截图')
    }
    await new Promise(resolve => setTimeout(resolve, 100))
  }
}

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

  /**
   * 主聊天的截图入口:截的是「右侧应用预览面板里的应用页面」,不是云电脑桌面。
   * 与助手里的 captureCurrentApp 共用执行体;区别只在主聊天需要等面板先打开。
   */
  clientTools.defineClientTool({
    name: 'captureAppPreview',
    description: '截取右侧「应用预览」面板当前可见的应用页面,保留表单、滚动和交互状态。'
      + '截图保存到当前会话工作区,并作为图片交给支持视觉的模型。'
      + '只截应用页面本身,不是整个桌面或云电脑;预览没打开时先调用 openAppPreview。'
      + '失败后不要反复重试,可改用工作区里的产物或让智能体读取页面信息。',
    parameters: {
      type: 'object',
      properties: {
        filename: { type: 'string', maxLength: 100, description: '可选 PNG 文件名' }
      },
      additionalProperties: false
    }
  }, async (args, context) => {
    await waitForAppPage()
    return captureAppPage(args, context)
  })
}
