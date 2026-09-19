/**
 * useChatRun:协议层已收敛到 @agenthub-cloud/chat,本文件只是旧返回形状的适配器。
 * 旧形状 {turns,status,activeRun,connectionState,...方法}(独立 refs)→ SDK {state,...方法}。
 * turns 是可写 computed:ChatView 存在 run.turns.value = [...] 直接赋值,set 转发 engine.setTurns。
 */
import { computed, onUnmounted } from 'vue'
import { useChatRun as useSdkChatRun } from '@agenthub-cloud/chat/vue'
import { client } from '../lib/chatClient'
import { clientToolsTraced } from '../chat/clientTools'
import { confirmDanger, toast } from '../utils/confirm'

export function useChatRun(options = {}) {
  const run = useSdkChatRun(client, {
    // SDK 已把 args 截到 280 字符作 argsPreview;confirmDanger 是两参(标题,正文),沿用旧弹窗文案。
    onToolConfirm: info => confirmDanger(
      '需要确认',
      `智能体请求执行危险操作「${info.name}」。\n\n${info.argsPreview || '(无入参预览)'}\n\n是否允许执行？`
    ),
    onNotice: message => toast(message),
    clientTools: clientToolsTraced,
    ...options
  })
  // 旧 composable 的 onBeforeUnmount 清理在 SDK 侧收口为 engine.destroy(),这里对齐旧清理时机。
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
    abort: run.abort
  }
}
