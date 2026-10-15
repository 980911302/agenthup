-- ----------------------------
-- 1、应用表(ai_app)
--
-- 「应用」= 生成软件的实体:一个会话或项目至多绑定一个应用。
-- 会话挂在项目下时绑项目(项目内所有会话共享该应用与工作区),否则绑会话本身。
--
-- 应用由工具在对话中按需自动创建(见 docs/应用模块.md):
-- 脚手架来自默认应用模版(解包到工作区 app/ 目录),数据空间由 AppDataService 供给
-- (Postgres schema app_{appId});本表只存身份与绑定关系。
--
-- ⚠️ 本脚本只能执行一次(除 create table if not exists 外无其他幂等保护)。
--    已有环境用本脚本;全新环境用 sql/init/18_ai_app.sql。
-- ----------------------------
create table if not exists ai_app (
  app_id           bigint(20)   not null auto_increment comment '应用ID(同时是数据空间 schema app_{id} 的编号)',
  app_name         varchar(100) not null                comment '应用名称(默认取会话标题)',
  description      varchar(500) default null            comment '应用描述',
  owner_user_id    bigint(20)   not null                comment '归属用户ID(sys_user.user_id)',
  session_id       varchar(64)  default null            comment '绑定的会话ID(会话未挂项目时)',
  project_id       bigint(20)   default null            comment '绑定的项目ID(会话挂项目时绑项目,项目内会话共享;与 session_id 二选一)',
  template_id      bigint(20)   default null            comment '创建时使用的模版ID(快照)',
  template_code    varchar(100) default null            comment '创建时模版编码(快照)',
  template_version varchar(50)  default null            comment '创建时模版版本(快照)',
  create_by        varchar(64)  default ''              comment '创建者',
  create_time      datetime                             comment '创建时间',
  update_by        varchar(64)  default ''              comment '更新者',
  update_time      datetime                             comment '更新时间',
  remark           varchar(500) default null            comment '备注',
  del_flag         char(1)      default '0'             comment '删除标志(0代表存在 2代表删除)',
  primary key (app_id),
  unique key uk_ai_app_session (session_id),
  unique key uk_ai_app_project (project_id),
  key idx_ai_app_owner (owner_user_id)
) engine=innodb auto_increment=100 comment = '应用表(生成软件的实体,一个会话/项目至多一个)';
