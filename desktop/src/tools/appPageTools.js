/**
 * 应用页面工具的渠道工具定义(应用助手专用)。
 *
 * <p>schema 与描述对齐 baize 的「应用页面工具库」
 * (`sql/postgresql/light-app-runtime-page-tools.sql` 里的 inputSchema)。
 * 自己拍脑袋写会漏三处,这三处正是「能不能真的填表单」的分界:
 * <ul>
 *   <li>{@code select} 的 value 是<b>选项文字</b>,不是 option 的 value 属性;</li>
 *   <li>{@code confirmed} 是<b>每个 action 各自一个</b> —— 一次调用里填完整张表,
 *       只对最后那个「提交」确认;</li>
 *   <li>{@code press} 的按键走独立的 {@code key},不跟 {@code value} 混用。</li>
 * </ul>
 *
 * <p>注册到 `assistantClientTools`(不是主聊天的 clientTools):这两个工具只在
 * 「使用者正打开某个应用页面」时有意义。
 *
 * <p>实际执行在页面里:后端往预览页与发布页的 HTML 注入了桥脚本
 * (见 ruoyi-system 的 AppPageBridge),这里只负责把请求转交给持有 iframe 的面板
 * (见 src/lib/appPageBridge.js)。
 */
import { callAppPage } from '../lib/appPageBridge'
import { uploadWorkspaceFile } from '../api/workspace'

/** data URL → File。截图本体不走 WebSocket,必须先落到会话工作区。 */
async function dataUrlToFile(dataUrl, filename) {
  const res = await fetch(dataUrl)
  const blob = await res.blob()
  const safe = String(filename || 'app-shot.png').replace(/[\\/:*?"<>|]/g, '_').slice(0, 100)
  return new File([blob], safe.endsWith('.png') ? safe : safe + '.png', { type: 'image/png' })
}

/**
 * 截取当前应用预览页并落到会话工作区。
 *
 * <p>主聊天和应用内助手共用:两边的触发入口不同(主聊天先 openAppPreview,助手本身就在应用里),
 * 但落盘与回传路径必须一致 —— 图片本体不过 WebSocket,先写 outputs/,再把相对路径交给
 * ChannelToolCallback 读回视觉上下文。
 */
export async function captureAppPage(args, ctx) {
  if (!ctx?.sessionId) throw new Error('当前没有会话,截图无法保存到工作区')
  const shot = await callAppPage('captureCurrentApp', args || {})
  if (!shot?.dataUrl) throw new Error('截图失败:页面没有返回图片')
  const file = await dataUrlToFile(shot.dataUrl, shot.filename)
  const res = await uploadWorkspaceFile(ctx.sessionId, file, null, undefined, 'ai')
  const item = res?.data
  if (!item?.path) throw new Error('截图上传到工作区失败')
  return {
    text: '已截取当前页面 ' + shot.width + '×' + shot.height + ',图片已保存到工作区:' + item.path,
    workspacePath: item.path
  }
}

export function registerAppPageTools(clientTools) {
  clientTools.defineClientTool({
    name: 'readCurrentApp',
    description: '读取使用者当前打开的应用页面:标题、打开着的弹窗,以及可见的按钮、链接、'
      + '输入框、下拉框、勾选框等可操作元素(每个带编号 ref、名称、当前值,以及必填、禁用、'
      + '在可视区外等状态;会保存、提交、删除数据的按钮标 risk: write)和页面主要文字。'
      + '有弹窗时只列出弹窗里的元素。操作页面前先调用;页面变化后重新读取,编号以最新一次为准。',
    parameters: {
      type: 'object',
      properties: {
        includeText: { type: 'boolean', description: '是否附带页面主要文字,默认 true' }
      },
      additionalProperties: false
    }
  }, async (args) => callAppPage('readCurrentApp', args || {}))

  clientTools.defineClientTool({
    name: 'operateCurrentApp',
    description: '按 readCurrentApp 返回的编号操作使用者当前打开的应用页面,和使用者自己点一样:'
      + 'click 点击按钮、链接、选项;fill 填写输入框;select 选择原生下拉框(value 写选项文字);'
      + 'check / uncheck 勾选;press 按键(key 如 Enter、Escape);scroll 滚动到元素'
      + '(不带 ref 时 value 可为 up、down、top、bottom)。按顺序执行,遇到失败就停下,'
      + '返回每步结果和操作后的页面。标有 risk: write 的按钮会保存、提交、删除或确认数据:'
      + '必须先向使用者说明要写入的内容并得到同意,再在这一步传 confirmed: true,未确认会被拒绝。'
      + '填写、打开弹窗、切换页面、查询不需要确认;使用者只让你填写时,填好就停下,请他检查后自己保存。'
      + '不代填密码,不选择文件。',
    parameters: {
      type: 'object',
      properties: {
        actions: {
          type: 'array',
          minItems: 1,
          maxItems: 20,
          description: '按顺序执行的操作',
          items: {
            type: 'object',
            properties: {
              action: {
                type: 'string',
                enum: ['click', 'fill', 'select', 'check', 'uncheck', 'press', 'scroll'],
                description: '动作类型'
              },
              ref: {
                type: 'string',
                maxLength: 10,
                description: 'readCurrentApp 返回的元素编号,如 kqz12;页面变化后要用新读取的编号'
              },
              value: {
                type: 'string',
                maxLength: 2000,
                description: 'fill 的内容、select 的选项文字,或不带 ref 时 scroll 的方向'
              },
              key: { type: 'string', maxLength: 30, description: 'press 的按键名' },
              confirmed: { type: 'boolean', description: '使用者已同意执行这一步的写入操作' }
            },
            required: ['action'],
            additionalProperties: false
          }
        }
      },
      required: ['actions'],
      additionalProperties: false
    }
  }, async (args) => callAppPage('operateCurrentApp', args || {}))

  clientTools.defineClientTool({
    name: 'captureCurrentApp',
    description: '截取使用者当前打开的应用页面可见区域,保留当前表单、滚动和交互状态。'
      + '图片保存到发起调用的应用会话工作区,并交给支持图片的模型。无需构建;'
      + '失败后不要反复重试,可改用 readCurrentApp 读取信息。',
    parameters: {
      type: 'object',
      properties: {
        filename: { type: 'string', maxLength: 100, description: '可选 PNG 文件名' }
      },
      additionalProperties: false
    }
  }, captureAppPage)

  clientTools.defineClientTool({
    name: 'getAppMethods',
    description: '获取当前应用页面的方法名称、用途和参数结构。调用业务方法前必须先读取;'
      + '页面刷新或清单变化后重新读取。应用没有声明方法时会明确报错(存量应用没有)。',
    parameters: { type: 'object', properties: {}, additionalProperties: false }
  }, async (args) => callAppPage('getAppMethods', args || {}))

  clientTools.defineClientTool({
    name: 'callAppMethod',
    description: '调用当前应用页面清单中声明的方法,参数必须符合其 inputSchema。'
      + '使用当前登录用户的应用身份;页面切换或清单版本改变时失败,须重新获取方法。'
      + '会改动数据的业务方法(审批、删除、批量改状态等)要先向使用者复述影响并得到同意再调用。',
    parameters: {
      type: 'object',
      properties: {
        name: { type: 'string', minLength: 1, maxLength: 128, description: '方法名,取自 getAppMethods 的清单' },
        args: { type: 'object', description: '方法入参,必须符合该方法的 inputSchema' },
        revision: { type: 'string', minLength: 1, maxLength: 128, description: 'getAppMethods 返回的清单版本' }
      },
      required: ['name', 'args', 'revision'],
      additionalProperties: false
    }
  }, async (args) => callAppPage('callAppMethod', args || {}))
}
