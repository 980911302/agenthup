-- ----------------------------
-- 应用模版(ai_app_template + 管理菜单)
--
-- 全新环境初始化脚本;与下面两个增量脚本等价,合并本文件是为了遵循
-- sql/init/README.md 注意事项 5(建新表/加新菜单的补丁必须并入 init):
--   sql/patches/ai_app_template.sql       表结构
--   sql/patches/ai_app_template_menu.sql  菜单 2150-2154
--
-- 模版 = 生成应用的脚手架包(zip),不绑定智能体;包体落磁盘
-- {ruoyi.ai.app.template-root}/{templateId}/package.zip,见 docs/应用模版管理.md。
--
-- 执行前置:14_ai_menu_regroup.sql(创建 2100「应用」分组)。
-- ----------------------------

-- 1. 应用模版表
drop table if exists ai_app_template;
create table ai_app_template (
  template_id    bigint(20)      not null auto_increment    comment '模版ID',
  template_code  varchar(100)    not null                   comment '模版编码(来自包内清单,创建后不可变,唯一)',
  template_name  varchar(100)    not null                   comment '模版名称(默认取清单,可改)',
  description    varchar(500)    default null               comment '模版描述',
  version        varchar(50)     not null                   comment '版本(来自包内清单)',
  file_name      varchar(255)    not null                   comment '包原始文件名',
  file_md5       varchar(32)     not null                   comment '包 MD5',
  file_size      bigint(20)      not null                   comment '包字节数',
  manifest       text            not null                   comment '规范化后的清单 JSON(code/name/description/version/platformFiles/appConfigFile)',
  is_default     char(1)         default '0'                comment '是否默认模版(0否 1是,全表至多一个)',
  sort           int(4)          default 0                  comment '显示顺序',
  status         char(1)         default '0'                comment '状态(0正常 1停用)',
  create_by      varchar(64)     default ''                 comment '创建者',
  create_time    datetime                                   comment '创建时间',
  update_by      varchar(64)     default ''                 comment '更新者',
  update_time    datetime                                   comment '更新时间',
  remark         varchar(500)    default null               comment '备注',
  del_flag       char(1)         default '0'                comment '删除标志(0代表存在 2代表删除)',
  primary key (template_id),
  unique key uk_ai_app_template_code (template_code),
  key idx_ai_app_template_default (is_default)
) engine=innodb auto_increment=100 comment = '应用模版表(生成应用的脚手架包)';

-- 2. 菜单与权限(挂在 2100「应用」下,仅授权管理员角色;可重复执行)
DELETE FROM sys_role_menu WHERE menu_id IN (2150, 2151, 2152, 2153, 2154);
DELETE FROM sys_menu WHERE menu_id IN (2150, 2151, 2152, 2153, 2154);

INSERT INTO sys_menu
  (menu_id, menu_name, parent_id, order_num, path, component, route_name, is_frame, is_cache,
   menu_type, visible, status, perms, icon, create_by, create_time, remark)
VALUES
  (2150, '应用模版', 2100, 10, 'appTemplate', 'ai/appTemplate/index', 'AiAppTemplate', 1, 0,
   'C', '0', '0', 'ai:appTemplate:list', 'build', 'admin', sysdate(),
   '生成应用的脚手架模版管理'),
  (2151, '模版查询', 2150, 1, '#', '', '', 1, 0,
   'F', '0', '0', 'ai:appTemplate:query', '#', 'admin', sysdate(), ''),
  (2152, '模版新增', 2150, 2, '#', '', '', 1, 0,
   'F', '0', '0', 'ai:appTemplate:add', '#', 'admin', sysdate(), ''),
  (2153, '模版修改', 2150, 3, '#', '', '', 1, 0,
   'F', '0', '0', 'ai:appTemplate:edit', '#', 'admin', sysdate(), ''),
  (2154, '模版删除', 2150, 4, '#', '', '', 1, 0,
   'F', '0', '0', 'ai:appTemplate:remove', '#', 'admin', sysdate(), '');

INSERT IGNORE INTO sys_role_menu (role_id, menu_id) VALUES
  (1, 2150), (1, 2151), (1, 2152), (1, 2153), (1, 2154);
