-- ============================================================================
-- 云电脑节点(cloudbox-server)→ 主应用的接入示例行
-- 前置:cloudbox-server 已启动(见 cloudbox-server/README.md),且同机的
--       tool-mcp-server 负责 bash/文件/工作区端点(两者共用一个 workspace-root)。
--
-- 本行插入后,DynamicMcpService 启动 connectAll 会拉这 12 个 vm* 工具
-- (vmNavigate/vmClick/vmFill/vmReadPage/vmScreenshot/vmScroll/vmKey/vmWaitFor +
--  vmDesktopScreenshot/vmDesktopClick/vmDesktopType/vmDesktopKey),
-- 按 tool_code 同步进 ai_tool,tool_type=2 (MCP)。
--
-- 与 ai_mcp_tool_server_demo.sql 的区别(别套错):
--   1. 工具名全部带 vm 前缀,与插件渠道工具(click/navigate/readPage…)不冲突,
--      因此 ruoyi.ai.tool.exec-tools-mode 保持 local 即可,不需要切 mcp。
--   2. 不提供 /ws 端点:工作区抽屉仍由 tool-mcp-server 提供,两边共享同一目录。
--   3. 导航等 load 上限 25s,低于主应用 client 默认 60s —— 无需放宽
--      mcp-request-timeout-ms;但若要调大 navigate-timeout-ms,必须同步放宽。
-- ============================================================================

insert into ai_mcp_server (server_name, server_code, transport, command, args, endpoint, env, status, remark)
values (
  '云电脑-浏览器与桌面',
  'cloudbox-server',
  'HTTP',
  null,
  null,
  -- 本地演示用 localhost;部署到云主机时改成该节点地址(如 ZeroTier 10.72.121.114:8091)
  'http://localhost:8091/mcp',
  null,
  '0',
  '云电脑节点暴露 vm* 浏览器(CDP)与桌面(xdotool/scrot)工具;工作区与 tool-mcp-server 共用'
);

-- 配套确认(application-ai.yml / 该行):
--   ruoyi.ai.tool.exec-tools-mode: local    # 保持不变,vm* 与本地执行工具不重名
--   tool-mcp-server 的 workspace-root 与 cloudbox-server 的
--   ruoyi.ai.tool.workspace-root 必须指向同一个持久卷目录,
--   否则截图产物落在一个抽屉看不见的地方。
