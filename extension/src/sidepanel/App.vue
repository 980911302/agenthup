<script setup>
import { onMounted } from 'vue'
import { useAuthStore } from '../stores/auth'
import { useTheme } from '@agenthub-cloud/ui'
import { AppToast } from '@agenthub-cloud/ui'
import { AppConfirm } from '@agenthub-cloud/ui'

const auth = useAuthStore()
const theme = useTheme()

onMounted(async () => {
  theme.initTheme()
  await auth.hydrate()
  if (auth.token) {
    try { await auth.fetchUser() } catch (_) { /* 过期交给路由 */ }
  }
})
</script>

<template>
  <router-view />
  <AppToast />
  <AppConfirm />
</template>
