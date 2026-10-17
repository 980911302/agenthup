<script setup>
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppPreviewPanel from '../components/AppPreviewPanel.vue'

/**
 * 分享链接落地页:`#/app/{appId}`
 *
 * <p>只有 appId,没有会话/项目 —— 同平台**任何已登录用户**打开都能使用这个应用,
 * 并且各自拥有自己的应用助手(运行项目按 (app, user) 唯一,历史与工作区互不可见)。
 * 没登录会被路由守卫拦到登录页,登录后自动回到这里。
 *
 * <p>刻意复用 AppPreviewPanel 而不是另写一份:iframe 数据上下文握手、页面桥绑定、
 * 助手浮窗都在里面,复制一套必然走偏。
 */
const route = useRoute()
const router = useRouter()

const appId = computed(() => route.params.appId)

function goHome() {
  router.push('/')
}
</script>

<template>
  <div class="shared-app">
    <AppPreviewPanel :visible="true" :app-id="appId" @close="goHome" />
  </div>
</template>

<style scoped>
.shared-app {
  width: 100%;
  height: 100vh;
  display: flex;
  min-width: 0;
}
</style>
