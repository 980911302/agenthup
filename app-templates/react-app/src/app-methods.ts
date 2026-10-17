/**
 * 应用业务方法 —— **页面按钮与应用助手共用的唯一执行入口**。
 *
 * 为什么要有这一层:
 *   - 页面工具(readCurrentApp / operateCurrentApp)只能做「人点得出来」的事;
 *     按单号生成单据、批量处理、跨表统计这类操作,靠点按钮做不出来;
 *   - 助手也不能直接查数据库表 —— 它没有、也不该有那么宽的口子。声明成方法后,
 *     助手调用的是**页面自己在用的那个 handler**:校验、错误提示、权限只有一份,
 *     数据访问走使用者自己的应用令牌,平台行级策略照旧生效。
 *
 * 怎么用:
 *   1. 在下面的 `appMethods` 里加一项(description 是给模型看的,写清「做什么、
 *      读还是写、有什么影响」;inputSchema 是它的入参结构);
 *   2. 页面上的按钮也调同一个 handler,例如 `appMethods.listRecords.handler(...)`;
 *   3. `registerAppMethods()` 在 main.tsx 里调一次,平台注入的桥会接住它。
 *
 * 注意:
 *   - 方法清单带版本(revision),重新注册后助手手里的旧版本会失效并被迫重读;
 *   - 只声明**这个应用真有**的能力。塞一堆用不上的方法只会让模型挑错。
 */
import { getAppContext, readAppInfo, table } from './data'
import type { FilterValue, ListOptions } from './data'

/** 调用上下文:目前只带取消信号,长任务里可用于提前退出 */
export interface MethodContext {
  signal: AbortSignal | null
}

/** 一个业务方法:给模型的说明 + 参数结构 + 真正的执行体 */
export interface MethodDefinition<Args extends object> {
  description: string
  inputSchema: Record<string, unknown>
  handler: (args: Args, context: MethodContext) => unknown | Promise<unknown>
}

/** listRecords 的入参 */
export interface ListRecordsArgs {
  table: string
  where?: Record<string, FilterValue>
  order?: string
  limit?: number
  offset?: number
}

const DEFAULT_LIMIT = 20
const MAX_LIMIT = 100

function clampLimit(value: number | undefined): number {
  if (typeof value !== 'number' || Number.isNaN(value)) {
    return DEFAULT_LIMIT
  }
  return Math.min(MAX_LIMIT, Math.max(1, Math.trunc(value)))
}

export const appMethods = {
  /**
   * 应用自身信息。模型据此知道「这是什么应用、跑在哪个数据空间」,
   * 但**不返回任何凭证** —— 数据访问靠页面自己的上下文,不需要模型看见令牌。
   */
  getAppInfo: {
    description: '获取应用名称、版本、应用标识与数据空间;不返回任何凭证。',
    inputSchema: {
      type: 'object',
      properties: {},
      additionalProperties: false,
    },
    handler: async (): Promise<Record<string, unknown>> => {
      const [info, context] = await Promise.all([readAppInfo(), getAppContext()])
      return {
        name: info.name,
        version: info.version,
        date: info.date,
        appId: context.appId,
        dataProfile: context.profile,
        note: '数据访问使用当前使用者的应用令牌,权限由平台行级策略决定',
      }
    },
  } satisfies MethodDefinition<Record<string, never>>,

  /**
   * 分页读数据表。这是助手回答「有多少条 / 最近有哪些」这类问题的通道,
   * 也让助手不必去猜页面上的数字。
   */
  listRecords: {
    description:
      '分页读取应用已登记的数据表,使用当前使用者的数据权限(只返回他有权查看、且未被行级策略过滤的记录)。返回本页记录与是否还有更多。',
    inputSchema: {
      type: 'object',
      properties: {
        table: {
          type: 'string',
          minLength: 1,
          maxLength: 63,
          description: '表名,小写字母开头,只含小写字母/数字/下划线',
        },
        where: {
          type: 'object',
          description: '等值过滤条件,如 {"status":"open"};需要范围/模糊等更复杂条件时,另写一个业务方法',
        },
        order: { type: 'string', maxLength: 100, description: '排序,如 "created_at.desc"' },
        limit: { type: 'integer', minimum: 1, maximum: MAX_LIMIT, description: '本页条数,默认 20' },
        offset: { type: 'integer', minimum: 0, description: '跳过多少条,用于翻页' },
      },
      required: ['table'],
      additionalProperties: false,
    },
    handler: async (args: ListRecordsArgs): Promise<Record<string, unknown>> => {
      const limit = clampLimit(args.limit)
      const options: ListOptions = {
        where: args.where,
        order: args.order,
        limit,
        offset: typeof args.offset === 'number' ? Math.max(0, Math.trunc(args.offset)) : undefined,
      }
      const rows = await table(args.table).list(options)
      return {
        table: args.table,
        count: rows.length,
        hasMore: rows.length >= limit,
        rows,
      }
    },
  } satisfies MethodDefinition<ListRecordsArgs>,
}

/**
 * 把方法注册给平台注入的桥。
 *
 * <p>不在平台里打开(本地 dev、直接开 dist 静态文件)时没有桥 —— 只打一条提示,
 * 不影响页面自己调用这些方法。
 */
export function registerAppMethods(): void {
  const host = (globalThis as {
    agenthubApp?: { registerMethods?: (definitions: unknown) => void }
  }).agenthubApp
  if (!host || typeof host.registerMethods !== 'function') {
    console.warn(
      '[agenthub] 未检测到平台注入的 agenthubApp.registerMethods:'
        + '应用助手将看不到业务方法(直接开静态文件时属正常)',
    )
    return
  }
  host.registerMethods(appMethods)
}
