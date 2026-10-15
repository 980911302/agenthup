// 应用数据 SDK(src/data.ts)测试。
//
// 运行(无需网络,校验上下文解析与请求构造):
//   node --test app-templates/tests/
//
// 真栈 CRUD(先起 deploy/supabase 并建好表,令牌用 deploy/supabase/mint-token.sh 生成):
//   AGENTHUB_SDK_IT=true \
//   AGENTHUB_SDK_API_BASE=http://127.0.0.1:3100 \
//   AGENTHUB_SDK_APP_TOKEN=<token> \
//   AGENTHUB_SDK_PROFILE=app_5 \
//   node --test app-templates/tests/

import { test, beforeEach } from 'node:test'
import assert from 'node:assert/strict'

import {
  AgenthubDataError,
  getAppContext,
  resetAppDataContext,
  table,
} from '../react-app/src/data.ts'

const realFetch = globalThis.fetch

beforeEach(() => {
  delete globalThis.AGENTHUB_APP_CONTEXT
  resetAppDataContext()
  globalThis.fetch = realFetch
})

function setContext() {
  globalThis.AGENTHUB_APP_CONTEXT = {
    appId: '5',
    apiBase: 'http://data.test/app-data/',
    appToken: 'test-token',
    profile: 'app_5',
  }
}

function capture() {
  const calls = []
  globalThis.fetch = async (url, init) => {
    calls.push({ url: String(url), init })
    return jsonResponse([])
  }
  return calls
}

function jsonResponse(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

test('没有宿主上下文时给出明确错误', async () => {
  await assert.rejects(
    () => getAppContext(),
    (error) => {
      assert.equal(error.name, 'AgenthubDataError')
      assert.match(error.message, /宿主上下文/)
      return true
    },
  )
})

test('list 生成正确的 URL、过滤条件与请求头', async () => {
  setContext()
  const calls = capture()

  const rows = await table('notes').list({
    where: { status: 'open', amount: { gte: 10 }, id: { in: [1, 2] } },
    order: 'created_at.desc',
    limit: 20,
  })

  assert.deepEqual(rows, [])
  assert.equal(calls.length, 1)
  // `(),` 被 URLSearchParams 百分号编码属正常 URL 语法,PostgREST 会解码(真栈用例里有 in 过滤的端到端验证)
  assert.equal(
    calls[0].url,
    'http://data.test/app-data/notes?order=created_at.desc&limit=20&status=eq.open&amount=gte.10&id=in.%281%2C2%29',
  )
  assert.equal(calls[0].init.method, 'GET')
  assert.equal(calls[0].init.headers.Authorization, 'Bearer test-token')
  assert.equal(calls[0].init.headers['Accept-Profile'], 'app_5')
  assert.equal(calls[0].init.headers['Content-Profile'], undefined)
})

test('insert / update / remove 走写入头并回读结果', async () => {
  setContext()
  const calls = capture()

  globalThis.fetch = async (url, init) => {
    calls.push({ url: String(url), init })
    if (init.method === 'DELETE') {
      return new Response(null, { status: 204 })
    }
    return jsonResponse([{ id: 7, content: 'x' }], init.method === 'POST' ? 201 : 200)
  }

  const inserted = await table('notes').insert({ content: 'x' })
  assert.deepEqual(inserted, [{ id: 7, content: 'x' }])
  assert.equal(calls[0].init.method, 'POST')
  assert.equal(calls[0].init.headers['Content-Profile'], 'app_5')
  assert.equal(calls[0].init.headers.Prefer, 'return=representation')
  assert.deepEqual(JSON.parse(calls[0].init.body), { content: 'x' })

  await table('notes').update(7, { content: 'y' })
  assert.equal(calls[1].url, 'http://data.test/app-data/notes?id=eq.7')
  assert.equal(calls[1].init.method, 'PATCH')

  await table('notes').remove(7)
  assert.equal(calls[2].init.method, 'DELETE')
  assert.equal(calls[2].url, 'http://data.test/app-data/notes?id=eq.7')
})

test('把 PostgREST 错误映射成带 code 的 AgenthubDataError', async () => {
  setContext()
  globalThis.fetch = async () =>
    jsonResponse({ code: '42501', message: 'permission denied for schema app_6' }, 403)

  await assert.rejects(
    () => table('notes').list(),
    (error) => {
      assert.equal(error.name, 'AgenthubDataError')
      assert.equal(error.code, '42501')
      assert.equal(error.status, 403)
      assert.match(error.message, /permission denied/)
      return true
    },
  )
})

test('令牌失效的错误信息带上处理提示', async () => {
  setContext()
  globalThis.fetch = async () => jsonResponse({ message: 'JWT expired' }, 401)

  await assert.rejects(
    () => table('notes').list(),
    (error) => {
      assert.match(error.message, /重新打开应用/)
      return true
    },
  )
})

test('表名不合法时本地直接拒绝', () => {
  assert.throws(() => table('Notes'), AgenthubDataError)
  assert.throws(() => table('../evil'), AgenthubDataError)
})

test('真栈 CRUD(需要 AGENTHUB_SDK_IT=true 与三个环境变量)', { skip: process.env.AGENTHUB_SDK_IT !== 'true' }, async () => {
  globalThis.fetch = realFetch
  globalThis.AGENTHUB_APP_CONTEXT = {
    appId: '5',
    apiBase: process.env.AGENTHUB_SDK_API_BASE,
    appToken: process.env.AGENTHUB_SDK_APP_TOKEN,
    profile: process.env.AGENTHUB_SDK_PROFILE,
  }
  resetAppDataContext()

  const notes = table('notes')
  const inserted = await notes.insert({ content: 'sdk live test' })
  assert.equal(inserted.length, 1, JSON.stringify(inserted))
  const id = inserted[0].id

  const listed = await notes.list({ where: { id }, limit: 1 })
  assert.equal(listed.length, 1)
  assert.equal(listed[0].content, 'sdk live test')

  // in 过滤:验证 ()、逗号被百分号编码后 PostgREST 仍能正确解析
  const inList = await notes.list({ where: { id: { in: [id, id + 100000] } } })
  assert.equal(inList.length, 1, JSON.stringify(inList))

  const updated = await notes.update(id, { content: 'sdk live updated' })
  assert.equal(updated[0].content, 'sdk live updated')

  await notes.remove(id)
  const after = await notes.list({ where: { id } })
  assert.equal(after.length, 0)
})
