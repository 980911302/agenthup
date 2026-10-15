-- ----------------------------
-- 「我的应用」菜单与权限(打开/预览自己创建的应用)。仅授予管理员角色;可重复执行。
--
-- 挂在 2100「应用」下(14_ai_menu_regroup 创建),与 AI 对话/智能体管理同组。
-- menu_id 取 2160-2161:2150-2154 已被应用模版占用,2160 起为空白段。
-- route_name 显式给 AiApp:RuoYi 前端路由 name 必须全局唯一(见 ai_menu_route_name_fix.sql)。
-- ----------------------------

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
