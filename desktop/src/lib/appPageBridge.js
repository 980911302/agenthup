/**
 * 应用页面桥:渠道工具 handler 与「持有 iframe 的面板」之间的请求通道。
 *
 * <p>为什么需要这层:渠道工具跑在 SDK 的工具注册表里,**拿不到组件实例**
 * (与 src/tools/appTools.js 里 openAppPreview 只投递一个请求是同一个原因)。
 * 而 postMessage 必须由持有 iframe 的组件来发。所以两边靠这个模块对接:
 * 面板启动时把自己注册成 caller,工具 handler 通过 callAppPage 调它。
 *
 * <p>同一时刻只允许一个 caller:桌面上只会打开一个应用预览面板。
 */

/** 由 AppPreviewPanel 注册:(name, args) => Promise<data>;未注册时为 null。 */
let caller = null

export function bindAppPageCaller(fn) {
  caller = typeof fn === 'function' ? fn : null
}

export function unbindAppPageCaller() {
  caller = null
}

/** 当前是否有一个可用的应用页面(助手据此判断工具能不能用)。 */
export function hasAppPage() {
  return caller !== null
}

/**
 * 调用应用页面上的能力。页面没打开时直接失败并给出可执行的提示,
 * 不要让模型对着一个超时干等 —— 它拿不到「为什么没反应」的信息。
 */
export async function callAppPage(name, args) {
  if (!caller) {
    throw new Error('当前没有打开应用页面:先让使用者在右侧打开这个应用的预览,再操作页面')
  }
  return caller(name, args)
}
