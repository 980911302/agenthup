-- 应用搭建技能:让搭建智能体在对话里按平台约定推进
-- 「应用自动创建 → 建表 → 写页面 → 构建 → 右侧预览验收」
--
-- 背景:个人助手(agent_code=code)此前没有应用搭建类的技能指导,建应用时只能凭工具说明摸索。
-- 关联方式:ai_agent_skill(技能与智能体是多对多中间表)。重复执行安全(not exists 守卫)。

insert into ai_skill (skill_code, skill_name, category, description, prompt_template, sort, status,
                      visibility, create_by, create_time, del_flag)
select 'app-builder',
       '应用搭建（React 工程化）',
       '编程',
       '用户要做一个应用/小系统/网页工具(记账、清单、打卡、展示页、数据台账等)时使用:定表结构 → 改 app/ 里的 React 代码 → 构建 → 右侧预览验收。含平台建表工具与硬约定。',
       '## 应用搭建 — 操作流程指南

用户要做「应用」(小系统、网页工具、展示页、数据台账……)时,按本指南推进。目标是交付一个能在右侧预览里跑起来、数据能存能读的应用,不是给一段代码片段。

### 0. 先对齐,再动手
- 用两三句话确认:解决什么问题、有哪几个页面、要存哪些数据。字段不确定就先给一版默认方案再问。
- 不要连环追问:给默认方案 + 一句确认即可;用户说「你定」就按最简可用版本开工。

### 1. 应用与模板(平台已就绪)
- 应用由平台按**当前会话/项目**自动创建并绑定:**第一次调用 `appDataListTables` / `appDataCreateTable` 时就会创建**,并把 React 模板解包到工作区 `app/` 目录(应用名取会话标题)。右侧会随之出现应用预览面板。
- 开工先 `ls app/`,再读 `app/AGENTS.md` —— 那是本应用的硬约定(文件职责、技术栈、编码规则、运行环境限制),与本技能冲突时以它为准。
- `app/AGENTS.md`、`app/check.sh`、`app/agenthub.app.json` 是平台文件,不要修改。

### 2. 数据先行(表结构只能走工具)
- `appDataListTables` 看现状(改表前必看,不要凭记忆);`appDataCreateTable` 建表;`appDataAddColumn` 加列(不能改列名或删列);`appDataDropTable` 删表(**调用前必须先向用户确认**)。
- 平台自动补 `id`(自增主键)与 `created_at`(创建时间),不要在字段里重复声明。
- 类型白名单:`text` / `int` / `bigint` / `numeric` / `bool` / `timestamptz` / `jsonb` / `uuid` / `date`。
- 命名:小写字母开头,只用小写字母、数字、下划线,用业务语义(不要 `data1`、`table2`)。
- **绝不**手写 DDL、直连数据库、用 bash 跑建表 SQL —— 平台的校验与隔离都挂在工具上。

### 3. 写页面(React + TypeScript + Vite)
- 页面放 `app/src/pages/`(一个页面一个文件),根组件 `app/src/App.tsx` 负责布局与 **hash 路由**(`#/xxx`);样式在 `app/src/styles.css` 的 token 上扩展。
- 数据读写**只用 `app/src/data.ts` 暴露的 `table(...)`**,不要另外拼 fetch、不要写死请求地址:

```ts
import { table } from "./data"

const notes = table("notes")
const rows = await notes.list({ where: { status: "open" }, order: "created_at.desc", limit: 20 })
await notes.insert({ content: "hello" })
await notes.update(1, { content: "updated" })
await notes.remove(1)
```

  过滤:等值直接给值;比较/集合用操作符对象(`{ gte: 10 }`、`{ in: [1, 2] }`、`{ like: "%x%" }`)。错误统一是 `AgenthubDataError`,带 PostgREST 错误码。
- 需要新依赖才 `pnpm add`,并说明用途;能用平台已有能力就不要引大依赖。

### 4. 每轮必做(构建 → 版本 → 自检)
1. `sh check.sh install`(首次或依赖变化后);
2. `sh check.sh build` —— TS strict,**类型不过就是构建不过**,按输出修到通过;
3. 更新 `app/version.json`:加功能进次版本号、修复进修订号,`date` 用当天;
4. 交付时说清:做了什么、验证了什么、哪些没验证。
- 平台的预览读的是 `app/dist` 产物:**不 build 就看不到变化**,改完必须构建。

### 5. 让用户看到效果
- 构建通过后调用 **`openAppPreview`**(桌面端的前端工具),右侧会弹出应用预览面板;面板已打开时会重新加载。没有这个工具时(管理端),提示用户点右侧悬浮的「应用」按钮。
- 预览空白或报错,先排查:是不是没构建、是不是用了被禁的 API、是不是写死了绝对路径。

### 6. 运行环境红线(应用跑在 iframe 隔离环境)
- 禁止 `localStorage` / `sessionStorage` / `indexedDB` / `document.cookie` —— 需要持久化就写数据表;
- 禁止 `alert` / `confirm` / `prompt`,用页面内组件做提示与确认;
- 不写登录/注册流程,不做整页跳转外部系统;
- 资源保持相对路径(Vite 的 `base` 不要改)。

### 7. 交付标准
- 移动端优先:窄屏单列可用,宽屏(≥768px)自适应留白;
- 列表有空态文案,异步操作有加载态与失败提示,表单有校验,危险操作二次确认;
- 文案用业务语言,不要出现「示例」「测试」这类占位词;
- 一个应用对应一个会话/项目,**不要为应用新建智能体**;用户要发布/分享时说明平台暂未开放,先交付可用预览。',
       20, '0', 'PUBLIC', 'admin', now(), '0'
from dual
where not exists (select 1 from ai_skill where skill_code = 'app-builder');

-- 关联到个人助手(按 agent_code 定位,避免硬编码 agent_id)
insert into ai_agent_skill (agent_id, skill_id, sort)
select a.agent_id, s.skill_id, 1
from ai_agent a
join ai_skill s on s.skill_code = 'app-builder'
where a.agent_code = 'code'
  and a.del_flag = '0'
  and not exists (select 1 from ai_agent_skill b
                  where b.agent_id = a.agent_id and b.skill_id = s.skill_id);
