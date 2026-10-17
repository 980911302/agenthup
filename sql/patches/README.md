# 增量补丁目录(patches)

供**已有环境**升级使用;全新环境直接用 [`../init/`](../init/)。

## 执行策略

- **对照执行,不要盲跑**:多数补丁是不带 `IF NOT EXISTS` 的裸 ALTER(85 个 SQL 里仅 18 个幂等),
  重复执行会报错。先查库(`information_schema` / `SHOW COLUMNS` / `\d`)确认缺哪块,再跑对应脚本。
- **顺序**:仓库历史于 2026-09-03 一次性导入,git 记录拿不到逐脚本先后;下文按
  「init 对应 → 域 → 版本后缀」整理。组间无强制依赖,同域内 v1/v2/v3 从低版本往高执行。
- **执行前看脚本头部注释**,部分脚本有前置说明或仅适用于特定场景。
- init 脚本多数不带 `IF NOT EXISTS`,**不要**对已有库直接重放 [`../init/`](../init/)。

## 一、已并入 init 的结构性补丁(36 个)

这批补丁已合并进 [`../init/`](../init/) 的 01–16 号脚本,对应关系见
[../init/README.md](../init/README.md) 的「与旧脚本的对应关系」表(init 01:ai_agent_appearance、
ai_agent_image_model、kb_phase1;02:ai_chat_attachment、ai_model_supply_refactor、
drop_ai_channel_weight、ai_model_visibility;03:ai_chat_session、ai_chat_context、ai_chat_run、
ai_trace_span、ai_chat_message_tokens_comment、ai_chat_session_kb、ai_project;04:ai_llm_call、
ai_llm_call_cache_tokens;05:ai_mcp_tool、ai_tool_policy、ai_remark、fix_ai_tool_description_length;
06:ai_job;07:各菜单脚本;08:sys_config/dict 部分、kb_settings;09:kb_pg、kb_acl_v2、
kb_index_policy_v1、kb_chunk_v2、kb_graph_index_previous;14:ai_menu_regroup;
15:ai_user_file_menu;16:oauth_keycloak)。老环境对照该表补齐缺口即可。

## 二、init 之外的增量补丁(44 个,按域分组)

- **agent**:`ai_agent_public.sql`、`ai_agent_type.sql`、`ai_agent_tts_model.sql`、`ai_agent_video_model.sql`
- **chat**:`ai_chat_message_tool_calls.sql`、`ai_chat_message_tokens_reestimate.sql`、
  `ai_chat_run_state_v2.sql`、`ai_chat_run_step_message_id.sql`、`ai_chat_run_step_output_data_path.sql`、
  `ai_chat_run_timestamp_backfill.sql`、`ai_chat_session_client.sql`、`ai_chat_special_event.sql`、
  `ai_chat_special_event_version.sql`
- **client**:`ai_client_runtime_profile.sql`、`ai_client_type_browser_ext.sql`
- **mcp**:`ai_mcp_demo.sql`、`ai_mcp_server_refactor.sql`、`ai_mcp_tool_server_demo.sql`
- **memory**:`ai_memory_extract_progress.sql`、`13_ai_memory_extract_backoff.sql`、`ai_memory_menu.sql`
- **menu**:`ai_menu_icons.sql`、`ai_menu_model_icon_fix.sql`、`ai_menu_route_name_fix.sql`
- **model**:`ai_model_channel_drop_del_flag.sql`、`ai_model_input_modalities.sql`
- **skill**:`ai_skill.sql`(建表)、`ai_skill_file.sql`、`ai_skill_image.sql`、`ai_skill_tts.sql`、`ai_skill_video.sql`
- **tool**:`ai_tool_pi_workspace.sql`、`ai_tool_soft_delete_scaffold.sql`
- **应用**:`ai_app_template.sql`(应用模版建表)、`ai_app_template_menu.sql`(菜单 2150-2154)、`ai_app.sql`(应用实体表)、`ai_app_menu.sql`(菜单 2160-2161)、`ai_app_publish.sql`(发布台账表)、`ai_app_runtime.sql`(应用内助手:项目用途列 + 应用的助手绑定 + 运行空间表)、`ai_skill_app_builder_publish.sql`(应用搭建技能补丁:定名 + 发布流程)
- **model 上游 / 个人文件**:`ai_upstream_model.sql`、`ai_user_file.sql`
- **kb(PostgreSQL)**:`kb_knowledge.sql`、`kb_document.sql`、`kb_engine_menu.sql`、`kb_graph.sql`、
  `kb_graph_v2.sql`、`kb_graph_community.sql`、`kb_graph_text_unit.sql`、`kb_acl_private_default_v3.sql`

## 三、捆绑执行器

- `kb_product_v2_migrate.sh`:一次性跑 `kb_acl_v2.sql` + `kb_index_policy_v1.sql`
  (原第三项 `kb_eval_v1.sql` 已随知识库质量评测功能整体移除而删除)。

## 四、修复 / 清理型(按需,一次性)

`drop_ai_agent_kb.sql`、`drop_unused_ai_plan_and_columns.sql`、`fix_ai_chat_run_step_self_parent.sql`、
`fix_ai_chat_session_message_count.sql`、`fix_ai_model_vision_enabled_null.sql`、
`clean_kb_references_v1.sql`、`cleanup_orphan_stat.sql` —— 仅在命中对应问题时执行。

## 维护约定

新增补丁放本目录并加进对应分组;属于「建新表 / 加菜单」的必须同步并入 [`../init/`](../init/)
并更新其清单(见 [../init/README.md](../init/README.md) 注意事项 5)。
