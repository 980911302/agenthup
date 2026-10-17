import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import App from './App'
import { registerAppMethods } from './app-methods'
import './styles.css'

const container = document.getElementById('root')
if (!container) {
  throw new Error('缺少 #root 挂载点')
}

// 先注册业务方法再挂载:应用助手随时可能调用,晚注册会先拿到「没有声明方法」
registerAppMethods()

createRoot(container).render(
  <StrictMode>
    <App />
  </StrictMode>,
)
