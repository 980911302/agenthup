import { useEffect, useState } from 'react'
import { readAppInfo, type AppInfo } from './data'

export default function App() {
  const [info, setInfo] = useState<AppInfo | null>(null)

  useEffect(() => {
    readAppInfo()
      .then(setInfo)
      .catch(() => setInfo(null))
  }, [])

  return (
    <>
      <header className="app-header">
        <h1 className="app-header__title">我的应用</h1>
      </header>

      <main className="app-main">
        <section className="card">
          <p className="muted">
            这是一个空白应用骨架。告诉搭建智能体你的业务需求,它会在这里把页面做出来。
          </p>
        </section>
      </main>

      <footer className="app-footer">
        {info ? `${info.name} · v${info.version}${info.date ? ` · ${info.date}` : ''}` : ''}
      </footer>
    </>
  )
}
