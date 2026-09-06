import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router from './router'
import { initUiBridge } from './lib/uiKit'
// UI 库组件样式(desktop 的全局 style.css 已提供 CSS 变量,无需 theme.css)
import '@agenthub-cloud/ui/css'
import './style.css'

const app = createApp(App)
app.use(createPinia()).use(router)
initUiBridge()
app.mount('#app')
