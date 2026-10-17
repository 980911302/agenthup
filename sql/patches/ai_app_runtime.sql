-- 应用内助手运行空间(MySQL 5.7+,幂等)
--
-- 三件事:
--   1) ai_project.project_type —— 运行空间项目要能从用户的「项目」列表里排除
--   2) ai_app.runtime_agent_id —— 一个应用一个助手
--   3) ai_app_runtime          —— (app, user) → 该使用者的独立运行项目
--
-- 为什么要「每个使用者一个运行项目」而不是共用一个:
--   应用里每个使用者的会话、历史、工作区必须互相隔离(baize 的
--   system_light_app_runtime 也是这个模型)。运行项目挂在使用者名下,
--   权限校验走既有的 SessionAccessGuard。
--
-- ⚠️ 顺序:必须先执行本脚本再部署新后端。新代码会 SELECT 这些列,
--    老库没列会直接报 Unknown column。(反方向安全:老代码不认新列。)

-- ---------- 1. 项目用途:运行空间项目不进用户的「项目」列表 ----------
set @project_type_ddl = (
  select if(
    exists(select 1 from information_schema.columns
            where table_schema = database() and table_name = 'ai_project'
              and column_name = 'project_type'),
    'select 1',
    'alter table ai_project add column project_type varchar(20) not null default ''normal'' comment ''用途(normal普通 application_runtime应用运行空间)'' after user_id'
  )
);
prepare project_type_stmt from @project_type_ddl;
execute project_type_stmt;
deallocate prepare project_type_stmt;

update ai_project set project_type = 'normal' where project_type is null or project_type = '';

-- ---------- 2. 一个应用一个助手 ----------
set @runtime_agent_ddl = (
  select if(
    exists(select 1 from information_schema.columns
            where table_schema = database() and table_name = 'ai_app'
              and column_name = 'runtime_agent_id'),
    'select 1',
    'alter table ai_app add column runtime_agent_id bigint(20) default null comment ''应用内助手智能体ID(ai_agent.agent_id,agent_type=app_runtime)'' after template_version'
  )
);
prepare runtime_agent_stmt from @runtime_agent_ddl;
execute runtime_agent_stmt;
deallocate prepare runtime_agent_stmt;

-- 唯一索引:一个助手只能属于一个应用,避免共用导致助手被两个应用抢
set @runtime_agent_idx = (
  select if(
    exists(select 1 from information_schema.statistics
            where table_schema = database() and table_name = 'ai_app'
              and index_name = 'uk_ai_app_runtime_agent'),
    'select 1',
    'create unique index uk_ai_app_runtime_agent on ai_app(runtime_agent_id)'
  )
);
prepare runtime_agent_idx_stmt from @runtime_agent_idx;
execute runtime_agent_idx_stmt;
deallocate prepare runtime_agent_idx_stmt;

-- ---------- 3. 使用者的运行空间 ----------
create table if not exists ai_app_runtime (
  id           bigint(20)   not null auto_increment comment '主键',
  app_id       bigint(20)   not null                comment '应用ID(ai_app.app_id)',
  user_id      bigint(20)   not null                comment '使用者ID(sys_user.user_id)',
  project_id   bigint(20)   not null                comment '该使用者在该应用下的运行项目ID(ai_project.project_id)',
  create_by    varchar(64)  default ''              comment '创建者',
  create_time  datetime                             comment '创建时间',
  update_by    varchar(64)  default ''              comment '更新者',
  update_time  datetime                             comment '更新时间',
  primary key (id),
  unique key uk_ai_app_runtime (app_id, user_id),
  unique key uk_ai_app_runtime_project (project_id),
  key idx_ai_app_runtime_user (user_id)
) engine=innodb comment = '应用运行空间(每个使用者在一个应用下有一个独立运行项目)';

-- 存量应用不回填:与 baize 一致,只对「执行本脚本之后新建的应用」生成助手。
-- 已建应用 runtime_agent_id 保持 NULL,打开时不挂助手。
