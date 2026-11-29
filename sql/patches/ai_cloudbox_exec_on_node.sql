-- ============================================================================
-- 把浏览器、桌面和执行型工具接入同一台云电脑
--
-- 目标:agent 的 bash / 文件 / 截图与云浏览器跑在同一台机器上,于是
--   - 它写的网页可以直接用 vmNavigate 打开 file:///data/workspace/... 自检;
--   - 截图落在节点工作区,前端工作区抽屉经 remote-workspace-base-url 能直接看到;
--   - 不再出现「bash 在一个 Ubuntu 容器里、浏览器在另一台机器上」的割裂。
--
-- 前置:节点上 tool-mcp-server 已启动(见 ai/cloudbox-server/deploy/README.md)。
-- ============================================================================

-- 1) 新装创建两行,已有记录则更新连接地址并复活软删除记录,保留工具关联的 ID。
set @cloudbox_origin = coalesce(@cloudbox_origin, 'http://10.72.121.4:8091');
set @workspace_origin = coalesce(@workspace_origin, 'http://10.72.121.4:8090');

insert into ai_mcp_server (server_name, server_code, transport, endpoint, status, del_flag, remark)
values
  ('云电脑-浏览器与桌面', 'cloudbox-server', 'HTTP',
   concat(@cloudbox_origin, '/mcp'), '0', '0', '云电脑上的浏览器和桌面工具'),
  ('云电脑-执行与工作区', 'builtin-exec-server', 'HTTP',
   concat(@workspace_origin, '/mcp'), '0', '0', '云电脑上的命令、文件和截图工具及工作区接口')
on duplicate key update
  transport = 'HTTP',
  endpoint = case server_code
    when 'cloudbox-server' then concat(@cloudbox_origin, '/mcp')
    else concat(@workspace_origin, '/mcp')
  end,
  status = '0',
  del_flag = '0',
  update_time = current_timestamp;

-- 2) 主应用配置(application-ai.yml 或容器 env,三选一,取值必须一致):
--    ruoyi.ai.tool.exec-tools-mode: mcp
--    ruoyi.ai.tool.remote-workspace-base-url: http://10.72.121.4:8090
--    ruoyi.ai.tool.mcp-request-timeout-ms: 600000
--
--    第三条不能省:远端 bash 上限 600s,而主应用 MCP client 默认 60s ——
--    超过 60s 的命令响应还没回来就被 client 掐断,模型只看到"调用超时"。
--
--    容器部署时用环境变量(UPPER_SNAKE):
--      RUOYI_AI_TOOL_EXEC_TOOLS_MODE=mcp
--      RUOYI_AI_TOOL_REMOTE_WORKSPACE_BASE_URL=http://10.72.121.4:8090
--      RUOYI_AI_TOOL_MCP_REQUEST_TIMEOUT_MS=600000

-- 3) 重启主应用后核对(应看到 8 个工具 tool_type=2):
--    select tool_code, tool_type, mcp_server_id
--      from ai_tool
--     where tool_code in ('bash','read','write','edit','grep','find','ls','captureScreenshot');
--
-- 4) 回滚:把 exec-tools-mode 改回 local、remote-workspace-base-url 留空,重启。
--    注意旧会话的文件仍在主应用本机,切回来才看得见。
