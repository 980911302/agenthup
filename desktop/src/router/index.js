import { createRouter, createWebHashHistory } from 'vue-router'
import { getToken } from '../utils/auth'

const router = createRouter({
  history: createWebHashHistory(),
  routes: [
    { path: '/login', name: 'login', component: () => import('../views/LoginView.vue'), meta: { public: true } },
    { path: '/', name: 'chat', component: () => import('../views/ChatView.vue') },
    // 分享链接:别人的应用。仍需登录(未登录时守卫带 redirect 回登录页),
    // 但不依赖会话/项目,也不要求是归属人 —— 数据令牌按当前登录用户签发。
    { path: '/app/:appId', name: 'shared-app', component: () => import('../views/SharedAppView.vue') }
  ]
})

router.beforeEach((to) => {
  if (to.meta.public) return true
  if (!getToken()) {
    return { path: '/login', query: to.path !== '/' ? { redirect: to.fullPath } : undefined }
  }
  return true
})

export default router
