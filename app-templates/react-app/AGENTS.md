# 应用搭建约定(平台文件,请勿修改)

你在一个隔离的会话工作区里开发和维护一个 React 应用。本文件是应用层面的硬约定,优先级高于一般习惯;与用户明确要求冲突时,先跟用户确认再动手。

## 1. 应用位置与文件职责

应用位于工作区的 `app/` 目录。开始工作先 `ls app/` 看现状。

| 文件 | 归属 | 说明 |
|---|---|---|
| `app/AGENTS.md` | 平台 | 本文件。不要改动,改坏了不会被自动恢复 |
| `app/check.sh` | 平台 | 自检脚本。不要改动 |
| `app/agenthub.app.json` | 平台 | 运行期配置(appId/apiBase),创建应用时由平台写入。只读,不要改 |
| `app/index.html` | 你 | Vite 入口 HTML |
| `app/src/main.tsx` | 你 | React 挂载入口 |
| `app/src/App.tsx` | 你 | 应用根组件(布局与路由在这里组织) |
| `app/src/pages/` | 你 | 页面组件,一个页面一个文件 |
| `app/src/components/` | 你 | 可复用组件 |
| `app/src/data.ts` | 你 | **数据访问层**:应用与平台数据能力的唯一对接点(见 §6) |
| `app/src/app-methods.ts` | 你 | **业务方法声明**:页面按钮与应用助手共用的执行入口(见 §6 末) |
| `app/src/styles.css` | 你 | 全局样式与设计 token |
| `app/vite.config.ts`、`tsconfig.json`、`package.json` | 你 | 工程配置;能不动就不动,确需调整先说明原因 |
| `app/version.json` | 你 | 应用自身版本,每轮交付前更新(见 §5) |

## 2. 技术栈与常用命令

React + TypeScript + Vite + pnpm(版本以 package.json 为准,Node ≥ 20.19)。

| 目的 | 命令 |
|---|---|
| 安装依赖 | `sh check.sh install`(内部走 pnpm,有锁文件按锁文件装) |
| 静态自检 | `sh check.sh` |
| 类型检查 + 构建 | `sh check.sh build`(默认产物 `dist/`) |
| 本地预览(可选) | `pnpm dev`(用完记得停掉,不要长期占端口) |

- TypeScript `strict` 已开启,**构建会先跑类型检查**,类型不过等于构建不过。
- 平台的预览从 **`app/dist`(构建产物)**提供静态文件:想让预览里看到最新效果,必须先 `sh check.sh build`。
- 加第三方依赖用 `pnpm add <包>`,并说明用途;能用平台已有能力就不要引大依赖。

## 3. 结构与编码约定

- 页面按 `src/pages/` 组织,根组件负责路由与整体布局;**路由用 hash(`#/xxx`)**——应用部署在子路径且没有服务端重写。
- 函数组件 + hooks;不要写 class 组件。
- 样式优先在 `src/styles.css` 的 token 与既有类上扩展,不要另起多套主题。
- 渲染用户输入用 JSX 文本插值(React 默认转义),不要用 `dangerouslySetInnerHTML`。

## 4. 运行环境约束

应用运行在宿主页面的 iframe 里(隔离环境),因此:

- 禁止 `localStorage` / `sessionStorage` / `indexedDB` / `document.cookie`;需要持久化时先跟用户说明,等平台能力开放。
- 禁止 `alert` / `confirm` / `prompt`,用页面内组件做提示与确认。
- 不写登录/注册流程,不做整页跳转到外部系统。
- 资源保持相对路径(`vite.config.ts` 里 `base: './'`,不要改成 `/`)。

## 5. 版本与自检(每轮必须)

1. 改完代码后更新 `app/version.json`:递增 `version`(加功能加次版本号,修复加修订号),`date` 改为当天(`date +%F`)。
2. 在 `app/` 目录执行 `sh check.sh build`,按输出修正直到通过。
3. 交付时说明:做了什么、验证了什么、哪些没验证。

## 6. 数据与平台工具(对接约定)

平台为应用提供一组**系统工具**(在应用会话中由平台挂载,由平台直连数据库执行;应用侧接触不到任何连接信息):

| 工具 | 用途 |
|---|---|
| `appDataListTables` | 列出当前应用的数据表与字段 |
| `appDataCreateTable` | 建表(字段名 / 类型 / 是否可空 / 默认值) |
| `appDataAddColumn` | 给已有表加字段(不能改列名或删列) |
| `appDataDropTable` | 删表(会要求用户确认) |

约定:

- **表结构只能通过这些工具创建和变更**:不要手写 DDL、不要直连数据库、不要用命令行建表——平台的校验与隔离都挂在工具上。
- **平台自动补两个字段**,不要在参数里重复声明:`id`(自增主键)与 `created_at`(创建时间)。
- 字段类型只用白名单:`text` / `int` / `bigint` / `numeric` / `bool` / `timestamptz` / `jsonb` / `uuid` / `date`。
- 表和字段命名:小写字母开头,只允许小写字母、数字、下划线(与工具校验一致);用业务语义命名,不要 `data1`、`table2`。
- 改表前先用 `appDataListTables` 看现状,不要凭记忆改。
- **应用运行期的数据读写**用模板自带的数据 SDK(`src/data.ts`):上下文(令牌 / 数据面地址 / schema)由宿主在打开应用时注入(平台 postMessage 握手,或本地联调时挂 `window.AGENTHUB_APP_CONTEXT`);本地直接静态打开时没有上下文,SDK 会给出明确错误。
- 用法 —— **所有数据访问都走 `src/data.ts` 暴露的 `table(...)`,不要另外拼 fetch、不要写死任何请求地址**:

  ```ts
  import { table } from './data'

  const notes = table('notes')
  const rows = await notes.list({ where: { status: 'open' }, order: 'created_at.desc', limit: 20 })
  await notes.insert({ content: 'hello' })
  await notes.update(1, { content: 'updated' })
  await notes.remove(1)
  ```

  过滤:等值直接给值(`{ status: 'open' }`);比较/集合用操作符对象(`{ gte: 10 }`、`{ in: [1, 2] }`、`{ like: '%x%' }`)。错误统一是 `AgenthubDataError`,带 PostgREST 错误码。
- 上面这些建表工具需要在智能体上勾选后才会挂载(平台管理员在「智能体管理」里配置),挂载后直接按本约定使用。

### 业务方法:`src/app-methods.ts`(应用助手靠它干活)

应用助手**不能直接查数据库**,也点不出「按单号生成单据、批量改状态、跨表统计」这类操作。
这些能力要你在 `src/app-methods.ts` 里声明成**业务方法** —— 助手通过 `getAppMethods` 拿到清单、
`callAppMethod` 调用,**执行的就是页面自己在用的那个 handler**。

模板已默认声明两个,直接可用:`getAppInfo`(应用名 / 版本 / 数据空间)、`listRecords`(分页读表,
用当前使用者权限)。业务需要更多就自己加,格式:

```ts
export const appMethods = {
  // 方法名(小写驼峰),助手看到的就是它
  approveByNo: {
    // 给模型看的一句话:做什么、读还是写、有什么影响。写清楚它才不会滥用
    description: '按单据号审批通过一条申请,会把状态改为 approved 并记录审批人与时间',
    inputSchema: {
      type: 'object',
      properties: { no: { type: 'string', description: '单据号' } },
      required: ['no'],
      additionalProperties: false,
    },
    handler: async (args: { no: string }) => {
      const rows = await table('leaves').list({ where: { no: args.no }, limit: 1 })
      if (!rows.length) throw new Error(`没找到单据号 ${args.no}`)
      // ...业务校验与写入
      return { no: args.no, ok: true }
    },
  },
}
```

硬约定:

- **页面按钮必须调同一个 handler**(如 `appMethods.approveByNo.handler({ no })`),不要页面一套、
  助手一套 —— 校验、错误文案、权限判断只有一份,两边行为才不会分叉。**只传 args,不要传第二个参数**
  (没有 `context` 可传;多传会直接类型检查报 `Expected 1 arguments`)。
- **数据访问仍然只走 `src/data.ts` 的 `table(...)`**:方法里不要另拼 fetch、不要直连数据库。
  权限由使用者自己的应用令牌与平台行级策略决定,不要自己造一套。
- **只声明这个应用真有的能力**。塞用不上的方法会让助手挑错;没声明的方法它就当作不存在。
- `description` 是写给模型看的,不是给人看的注释:动词 + 对象 + 影响(读 / 写 / 不可逆)。
- 写操作(改状态、删数据)在**页面侧**要二次确认;助手侧会在动手前向使用者复述并征得同意。
- 加完方法**不用改别处**,`registerAppMethods()` 已在 `main.tsx` 里调过,重新构建即生效。
- 方法清单带版本号:应用重新加载或重新注册后,助手手里的旧清单会失效并被迫重读,
  所以不要指望「跨刷新沿用旧参数」。

## 7. 页面质量要求

- 移动端优先:窄屏单列可用,宽屏(`min-width: 768px`)自适应放大留白。
- 列表页要有空态文案;异步操作要有加载态和失败提示。
- 表单要有校验与清晰的错误提示;危险操作要二次确认。
- 文案用业务语言,不要出现「示例」「测试」这类占位词。

## 8. 发布到公网域名

平台可以把**构建产物**发布成一个公网 HTTPS 站点(用户填域名前缀,平台补固定后缀,形如
`https://前缀.<平台后缀>/`)。与开发相关的约定:

- **发布的是 `app/dist` 快照**:代码改完必须 `sh check.sh build` 通过后再发布;不重新发布,线上仍是
  上一版(预览会先变、线上不变,别把两者混为一谈)。
- **域名前缀只能用小写英文字母、数字、连字符**(不能中文、下划线、空格;长度 3~40;不能以连字符
  开头/结尾);`www`/`admin`/`api`/`oauth2` 等是保留前缀。域名由用户确认,不要自己占用。
- 发布页是**真正的公开站点**,没有宿主页的 iframe 隔离与上下文注入:
  - 因此**不要依赖 `postMessage` 握手取数据上下文**——发布后拿不到(依赖 `src/data.ts` 读数据的
    页面在公网域名下会报「没有上下文」,这是已知限制,需要时先向用户说明);
  - 不要把内部地址、口令、测试数据、用户隐私写进页面;
  - 浏览器存储 API 仍然禁止(公网环境同样按这条来,保持行为一致)。
- 路由继续用 **hash**(`#/xxx`):平台对无扩展名的深链会回落到 `index.html`,但 hash 路由不依赖这条
  回落,更稳。

