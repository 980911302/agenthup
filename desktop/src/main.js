import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router from './router'
import { initUiBridge } from './lib/uiKit'
import './style.css'

const app = createApp(App)
app.use(createPinia()).use(router)
initUiBridge()
app.mount('#app')
