-- ----------------------------
-- 应用模版管理菜单与权限。仅授予管理员角色;可重复执行。
--
-- 挂在 2100「应用」下(该分组由 14_ai_menu_regroup 创建):应用模版是「应用」产品线的配置面。
--
-- menu_id 取 2150-2154:07_ai_menu.sql 会反复清空 2130-2149 保留段,2150 起为空。
-- route_name 显式给 AiAppTemplate:RuoYi 前端路由 name 由 route_name(缺省取 path)推导且必须
-- 全局唯一,不显式指定会与系统同名路由冲突(参考 ai_menu_route_name_fix.sql)。
-- ----------------------------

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
