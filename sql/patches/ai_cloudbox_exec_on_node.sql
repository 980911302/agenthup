-- ============================================================================
-- 把「执行型工具」整体搬到云电脑节点(可选)
--
-- 目标:agent 的 bash / 文件 / 截图与云浏览器跑在同一台机器上,于是
--   - 它写的网页可以直接用 vmNavigate 打开 file:///data/workspace/... 自检;
--   - 截图落在节点工作区,前端工作区抽屉经 remote-workspace-base-url 能直接看到;
--   - 不再出现「bash 在一个 Ubuntu 容器里、浏览器在另一台机器上」的割裂。
--
-- 前置:节点上 tool-mcp-server 已启动(见 ai/cloudbox-server/deploy/README.md)。
-- ============================================================================

-- 1) 指向云电脑上的 tool-mcp-server,并确保这一行是"启用且未删除"。
--    ⚠️ del_flag 必须是 '0':软删除时光改 status 不会被 connectAll 选中,
--       症状是启动日志「启用数量」少一个、ai_tool 里那 8 个工具仍是本地 tool_type=1。
update ai_mcp_server
   set endpoint = 'http://10.72.121.114:8090/mcp',
       status   = '0',
       del_flag = '0',
       remark   = '云电脑上的内置执行工具(bash/文件/截图)+ /ws 工作区端点'
 where server_code = 'builtin-exec-server';

-- 若节点地址不同,改上面的 endpoint;若该行不存在,用 ai_mcp_tool_server_demo.sql 的
-- insert 模板建一行(server_code 必须仍是 'builtin-exec-server')。

-- 2) 主应用配置(application-ai.yml 或容器 env,三选一,取值必须一致):
--    ruoyi.ai.tool.exec-tools-mode: mcp
--    ruoyi.ai.tool.remote-workspace-base-url: http://10.72.121.114:8090
--    ruoyi.ai.tool.mcp-request-timeout-ms: 600000
--
--    第三条不能省:远端 bash 上限 600s,而主应用 MCP client 默认 60s ——
--    超过 60s 的命令响应还没回来就被 client 掐断,模型只看到"调用超时"。
--
--    容器部署时用环境变量(UPPER_SNAKE):
--      RUOYI_AI_TOOL_EXEC_TOOLS_MODE=mcp
--      RUOYI_AI_TOOL_REMOTE_WORKSPACE_BASE_URL=http://10.72.121.114:8090
--      RUOYI_AI_TOOL_MCP_REQUEST_TIMEOUT_MS=600000

-- 3) 重启主应用后核对(应看到 8 个工具 tool_type=2):
--    select tool_code, tool_type, mcp_server_id
--      from ai_tool
--     where tool_code in ('bash','read','write','edit','grep','find','ls','captureScreenshot');
--
-- 4) 回滚:把 exec-tools-mode 改回 local、remote-workspace-base-url 留空,重启。
--    注意旧会话的文件仍在主应用本机,切回来才看得见。
