/**
 * 应用页面工具的渠道工具定义(应用助手专用)。
 *
 * <p>注册到 `assistantClientTools`(不是主聊天的 clientTools):
 * 这两个工具只在「使用者正打开某个应用页面」时有意义,主聊天不该出现它们。
 *
 * <p>实际执行在页面里:后端往预览页与发布页的 HTML 注入了桥脚本
 * (见 ruoyi-system 的 AppPageBridge),这里只负责把请求转交给持有 iframe 的面板
 * (见 src/lib/appPageBridge.js)。
 */
import { callAppPage } from '../lib/appPageBridge'

export function registerAppPageTools(clientTools) {
  clientTools.defineClientTool({
    name: 'readCurrentApp',
    description: '读取使用者当前打开的应用页面:列出可见的按钮、链接、输入框、下拉框、'
      + '勾选框(每项带编号、名称、当前值,以及是否为写入操作),并附页面主要文字。'
      + '有弹窗时只列弹窗里的元素。回答「页面上有什么」「这个字段现在填的是什么」之前先读;'
      + '操作页面前也必须先读,因为操作要用本次读取得到的编号。',
    parameters: { type: 'object', properties: {} }
  }, async () => callAppPage('readCurrentApp', {}))

  clientTools.defineClientTool({
    name: 'operateCurrentApp',
    description: '像使用者一样操作当前应用页面:按 readCurrentApp 给出的编号执行'
      + '点击(click)、填写(fill)、选择(select)、勾选(check/uncheck)、按键(press)、'
      + '滚动(scroll),按数组顺序执行。编号来自最近一次 readCurrentApp,页面变化后会失效,'
      + '此时要重新读取。**会改动数据的操作(保存、提交、删除、确定、审核等按钮,'
      + 'readCurrentApp 里标为 risk=write)必须先向使用者说明要写入什么并得到同意,'
      + '然后在本次调用里传 confirmed=true**;使用者只让你填写时,填好就停下让他自己保存。',
    parameters: {
      type: 'object',
      properties: {
        actions: {
          type: 'array',
          description: '要执行的动作,按顺序执行;一步失败即停止',
          items: {
            type: 'object',
            properties: {
              id: { type: 'string', description: 'readCurrentApp 返回的元素编号' },
              action: {
                type: 'string',
                enum: ['click', 'fill', 'select', 'check', 'uncheck', 'press', 'scroll'],
                description: '动作类型'
              },
              value: { type: 'string', description: 'fill 的文本 / select 的选项值 / press 的按键,默认 Enter' }
            },
            required: ['action']
          }
        },
        confirmed: {
          type: 'boolean',
          description: '本次操作包含写入时,使用者已明确同意才传 true;否则页面会拒绝执行'
        }
      },
      required: ['actions']
    }
  }, async (args) => callAppPage('operateCurrentApp', args || {}))
}
