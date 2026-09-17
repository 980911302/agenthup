/**
 * useChatRun:协议层已收敛到 @agenthub-cloud/chat,本文件只是旧返回形状的适配器。
 * 旧形状 {turns,status,activeRun,connectionState,...方法}(独立 refs)→ SDK {state,...方法}。
 * turns 是可写 computed:页面存在 run.turns.value = [...] 直接赋值,set 转发 engine.setTurns。
 * 确认框语义与旧版一致:ElMessageBox 的 cancel/close 都视为拒绝并回传 false(防工具线程挂起)。
 */
import { computed, onUnmounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useChatRun as useSdkChatRun } from '@agenthub-cloud/chat/vue'
import { client } from '@/lib/chatClient'

export function useChatRun(options = {}) {
  const run = useSdkChatRun(client, {
    onToolConfirm: info => ElMessageBox.confirm(
      `智能体请求执行危险操作「${info.name}」。

${info.argsPreview || '(无入参预览)'}

是否允许执行？`,
      { confirmButtonText: '允许', cancelButtonText: '拒绝', type: 'warning', distinguishCancelAndClose: true }
    ).then(() => true).catch(() => false),
    onNotice: (message, type) => ElMessage({ message, type: type || 'info' }),
    ...options
  })
  // 旧 composable 的 onBeforeUnmount 清理(detach + 退订会话 + 释放长连接 + 摘连接监听)
  // 在 SDK 侧收口为 engine.destroy(),这里对齐旧清理时机。
  // 漏掉它的后果不只是"少清理一点":engine 构造时会 client.rpc.retain() 并注册连接状态监听,
  // 而 SDK 自带的 Vue 包装只做 onUnmounted(off)(摘监听、不释放 retain)。于是每次进出聊天路由
  // retainCount 单调递增、WebSocket 永不再关闭,旧引擎还会继续把事件写进已卸载组件的 state。
  // desktop / extension 各自的 composable 都调了,此前只有本端漏了。
  onUnmounted(() => run.destroy())
  return {
    turns: computed({
      get: () => run.state.value.turns,
      set: value => run.setTurns(value)
    }),
    status: computed({ get: () => run.state.value.status, set: v => { run.state.value.status = v } }),
    activeRun: computed(() => run.state.value.activeRun),
    connectionState: computed(() => run.state.value.connectionState),
    send: run.send,
    resume: run.resume,
    recoverSession: run.recoverSession,
    watchSession: run.watchSession,
    reconcileRun: run.reconcileRun,
    setTurns: run.setTurns,
    detach: run.detach,
    abort: run.abort,
    destroy: run.destroy
  }
}
