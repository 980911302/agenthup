/**
 * 应用数据 SDK:应用与平台数据能力的唯一对接点。
 *
 * 上下文(令牌 / apiBase / profile)由宿主在打开应用时注入:
 *  - 宿主 postMessage 握手:应用发 `agenthub-app:hello`,宿主回 `agenthub-app:context`;
 *  - 或直接把上下文挂到 `window.AGENTHUB_APP_CONTEXT`(本地联调 / 简单宿主)。
 *
 * 用法:
 *   const notes = table('notes')
 *   await notes.list({ where: { status: 'open' }, order: 'created_at.desc', limit: 20 })
 *   await notes.insert({ content: 'hello' })
 *   await notes.update(1, { content: 'updated' })
 *   await notes.remove(1)
 *
 * 表结构由平台系统工具创建(appDataCreateTable 等,见 AGENTS.md §6);
 * 页面里不要另写 fetch 或写死任何接口地址,数据访问全部经由本文件。
 */

export interface AppContext {
  appId: string
  apiBase: string
  appToken: string
  profile: string
  expiresAt?: number
}

import versionJson from '../version.json'

export interface AppInfo {
  name: string
  version: string
  date: string
}

/** SDK 统一错误:code 为 PostgREST 错误码(如 42501/PGRST205),status 为 HTTP 状态 */
export class AgenthubDataError extends Error {
  code?: string
  status?: number
  detail?: unknown

  constructor(message: string, options?: { code?: string; status?: number; detail?: unknown }) {
    super(message)
    this.name = 'AgenthubDataError'
    this.code = options?.code
    this.status = options?.status
    this.detail = options?.detail
  }
}

const CONTEXT_GLOBAL_KEY = 'AGENTHUB_APP_CONTEXT'
const HANDSHAKE_TIMEOUT_MS = 15_000
const HELLO_MESSAGE = 'agenthub-app:hello'
const CONTEXT_MESSAGE = 'agenthub-app:context'

let cachedContext: AppContext | null = null

/** 上下文变更(重新打开应用/宿主刷新令牌)时清缓存,下次访问重新获取 */
export function resetAppDataContext(): void {
  cachedContext = null
}

export async function getAppContext(): Promise<AppContext> {
  if (cachedContext) {
    return cachedContext
  }
  const injected = (globalThis as Record<string, unknown>)[CONTEXT_GLOBAL_KEY]
  if (isAppContext(injected)) {
    cachedContext = normalizeContext(injected)
    return cachedContext
  }
  cachedContext = normalizeContext(await requestContextFromHost())
  return cachedContext
}

function isAppContext(value: unknown): value is AppContext {
  const context = value as AppContext | null
  return Boolean(context && context.appToken && context.apiBase && context.profile)
}

function normalizeContext(context: AppContext): AppContext {
  if (!isAppContext(context)) {
    throw new AgenthubDataError('应用上下文不完整:至少需要 appToken、apiBase 与 profile')
  }
  return { ...context, apiBase: context.apiBase.replace(/\/+$/, '') }
}

/** 与宿主的握手:发 hello,等 context(宿主必须校验消息来源是应用 iframe) */
function requestContextFromHost(): Promise<AppContext> {
  const hostWindow = typeof window !== 'undefined' && window.parent !== window ? window.parent : null
  if (!hostWindow) {
    return Promise.reject(
      new AgenthubDataError(
        '没有拿到宿主上下文:请通过平台打开应用;本地联调时可在控制台设置 window.AGENTHUB_APP_CONTEXT',
      ),
    )
  }
  return new Promise<AppContext>((resolve, reject) => {
    const timer = setTimeout(() => {
      window.removeEventListener('message', onMessage)
      reject(new AgenthubDataError('等待宿主上下文超时(15 秒)'))
    }, HANDSHAKE_TIMEOUT_MS)

    function onMessage(event: MessageEvent) {
      const data = event.data as { type?: string; context?: unknown } | null
      if (!data || data.type !== CONTEXT_MESSAGE || !isAppContext(data.context)) {
        return
      }
      clearTimeout(timer)
      window.removeEventListener('message', onMessage)
      resolve(data.context)
    }

    window.addEventListener('message', onMessage)
    hostWindow.postMessage({ type: HELLO_MESSAGE }, '*')
  })
}

// ==================== 表读写 ====================

export type FilterOperator =
  | 'eq'
  | 'neq'
  | 'gt'
  | 'gte'
  | 'lt'
  | 'lte'
  | 'like'
  | 'ilike'
  | 'in'
  | 'is'

/** 过滤值:直接给等值,或给 { 操作符: 值 }(in 用数组,is 用 null/true/false) */
export type FilterValue =
  | string
  | number
  | boolean
  | null
  | Partial<Record<FilterOperator, string | number | boolean | null | Array<string | number>>>

export interface ListOptions {
  select?: string
  where?: Record<string, FilterValue>
  order?: string
  limit?: number
  offset?: number
}

export interface TableClient<T extends Record<string, unknown>> {
  list(options?: ListOptions): Promise<T[]>
  insert(row: Partial<T> | Array<Partial<T>>): Promise<T[]>
  update(id: number | string, patch: Partial<T>): Promise<T[]>
  remove(id: number | string): Promise<void>
}

export function table<T extends Record<string, unknown> = Record<string, unknown>>(name: string): TableClient<T> {
  if (!/^[a-z][a-z0-9_]{0,62}$/.test(name)) {
    // 与平台建表工具同一命名规则:拼错的表名在这里就挡住,不发无效请求
    throw new AgenthubDataError(`表名不合法: ${name}(小写字母开头,仅小写字母/数字/下划线)`)
  }
  const path = `/${name}`
  return {
    async list(options: ListOptions = {}) {
      const response = await send({ method: 'GET', url: path + buildQuery(options) })
      return (await parseBody(response)) as T[]
    },
    async insert(row) {
      const response = await send({ method: 'POST', url: path, body: row, write: true })
      return (await parseBody(response)) as T[]
    },
    async update(id, patch) {
      const response = await send({ method: 'PATCH', url: byId(path, id), body: patch, write: true })
      return (await parseBody(response)) as T[]
    },
    async remove(id) {
      await send({ method: 'DELETE', url: byId(path, id), write: true })
    },
  }
}

function byId(path: string, id: number | string): string {
  return `${path}?id=eq.${encodeURIComponent(String(id))}`
}

function buildQuery(options: ListOptions): string {
  const params = new URLSearchParams()
  if (options.select) params.set('select', options.select)
  if (options.order) params.set('order', options.order)
  if (options.limit != null) params.set('limit', String(options.limit))
  if (options.offset != null) params.set('offset', String(options.offset))
  for (const [column, value] of Object.entries(options.where ?? {})) {
    params.set(column, encodeFilter(value))
  }
  const query = params.toString()
  return query ? `?${query}` : ''
}

function encodeFilter(value: FilterValue): string {
  if (value === null) {
    return 'is.null'
  }
  if (typeof value !== 'object') {
    return `eq.${value}`
  }
  const entry = Object.entries(value)[0]
  if (!entry) {
    return 'not.is.null'
  }
  const [operator, operand] = entry
  if (Array.isArray(operand)) {
    return `${operator}.(${operand.join(',')})`
  }
  if (operand === null) {
    return `${operator}.null`
  }
  return `${operator}.${operand}`
}

async function send(options: {
  method: string
  url: string
  body?: unknown
  write?: boolean
}): Promise<Response> {
  const context = await getAppContext()
  const headers: Record<string, string> = {
    Authorization: `Bearer ${context.appToken}`,
  }
  if (options.write) {
    headers['Content-Profile'] = context.profile
    headers['Prefer'] = 'return=representation'
  } else {
    headers['Accept-Profile'] = context.profile
  }
  if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json'
  }

  const response = await fetch(`${context.apiBase}${options.url}`, {
    method: options.method,
    headers,
    body: options.body === undefined ? undefined : JSON.stringify(options.body),
  })
  if (!response.ok) {
    throw await toDataError(response)
  }
  return response
}

async function toDataError(response: Response): Promise<AgenthubDataError> {
  let detail: unknown = null
  try {
    detail = await response.json()
  } catch {
    // 非 JSON 错误体(网关 HTML 等)忽略,按状态码给消息
  }
  const parsed = detail as { code?: string; message?: string } | null
  const hint = response.status === 401 ? '(令牌无效或已过期,请重新打开应用获取新上下文)' : ''
  const message = parsed?.message
    ? `${parsed.code ?? response.status}: ${parsed.message}${hint}`
    : `数据请求失败(HTTP ${response.status})${hint}`
  return new AgenthubDataError(message, { code: parsed?.code, status: response.status, detail })
}

async function parseBody(response: Response): Promise<unknown> {
  if (response.status === 204) {
    return []
  }
  try {
    return await response.json()
  } catch {
    return []
  }
}

// ==================== 应用自身信息 ====================

/** 读取 version.json(仅供页脚展示,不涉及平台数据接口) */
export async function readAppInfo(): Promise<AppInfo> {
  // 构建期内联,不在运行时 fetch:根目录的 version.json 不会进 dist(Vite 只复制 public/),
  // 之前这样取在预览里必然 404,连累 app-methods 的 getAppInfo 一起抛错。
  return versionJson
}
