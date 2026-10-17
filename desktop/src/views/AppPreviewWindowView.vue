<script setup>
import { computed, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import AppPreviewPanel from '../components/AppPreviewPanel.vue'

/**
 * 独立预览页:`#/preview/{appId}`
 *
 * <p>对齐 baize 的「全屏预览」—— 从预览面板点「在新窗口打开」开出来的一页,
 * **只有应用本身**:没有分享/发布/链接那排顶栏,也没有助手浮窗,适合投影或发给客户看。
 *
 * <p>为什么不直接 `window.open(iframe 的地址)`:应用靠宿主注入上下文
 * (hello → context,含 appToken/apiBase/schema)才能读数据,独立窗口里没有宿主,
 * 应用会直接报「没有拿到宿主上下文」。这一页自己调 openApp 换一张新票据、再当宿主,
 * 所以复用的是 AppPreviewPanel 的 bare 模式,而不是另写一份 iframe 逻辑。
 */
const route = useRoute()

const appId = computed(() => route.params.appId)

function onOpened(data) {
  if (data?.appName) document.title = `${data.appName} · 预览`
}

onMounted(() => {
  document.title = '应用预览'
})
</script>

<template>
  <div class="preview-window">
    <AppPreviewPanel :visible="true" :app-id="appId" bare @opened="onOpened" />
  </div>
</template>

<style scoped>
.preview-window {
  width: 100%;
  height: 100vh;
  display: flex;
  min-width: 0;
  background: #ffffff;
}
</style>
