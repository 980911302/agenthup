-- ----------------------------
-- 应用(ai_app + 「我的应用」菜单)
--
-- 全新环境初始化脚本;与下面两个增量脚本等价,合并本文件是为了遵循
-- sql/init/README.md 注意事项 5:
--   sql/patches/ai_app.sql       表结构
--   sql/patches/ai_app_menu.sql  菜单 2160-2161
--
-- 「应用」= 生成软件的实体:一个会话或项目至多绑定一个应用。
-- 会话挂在项目下时绑项目(项目内所有会话共享该应用与工作区),否则绑会话本身。
-- 应用由工具在对话中按需自动创建(见 docs/应用模块.md)。
--
-- 执行前置:14_ai_menu_regroup.sql(创建 2100「应用」分组)。
-- ----------------------------

drop table if exists ai_app;
create table ai_app (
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

-- 2. 「我的应用」菜单与权限(挂在 2100「应用」下,仅授权管理员角色;可重复执行)
DELETE FROM sys_role_menu WHERE menu_id IN (2160, 2161);
DELETE FROM sys_menu WHERE menu_id IN (2160, 2161);

INSERT INTO sys_menu
  (menu_id, menu_name, parent_id, order_num, path, component, route_name, is_frame, is_cache,
   menu_type, visible, status, perms, icon, create_by, create_time, remark)
VALUES
  (2160, '我的应用', 2100, 11, 'mine', 'ai/app/index', 'AiApp', 1, 0,
   'C', '0', '0', 'ai:app:list', 'table', 'admin', sysdate(),
   '列出自己创建的应用并打开预览'),
  (2161, '应用查询', 2160, 1, '#', '', '', 1, 0,
   'F', '0', '0', 'ai:app:query', '#', 'admin', sysdate(), '');

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (1, 2160), (1, 2161);

