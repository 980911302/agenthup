package com.ruoyi.cloudbox;

import java.time.Duration;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.ruoyi.cloudbox.live.LiveActivity;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.tool.WorkspaceContext;
import com.ruoyi.system.tool.WorkspaceSandbox;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.servlet.http.HttpServlet;

/**
 * 把 GUI 工具曝光成 streamable HTTP 上的 MCP 服务端(默认 {@code /mcp})。
 *
 * <p>装配方式与 {@code tool-mcp-server} 的 McpToolBootstrap 完全一致 —— 主应用的
 * {@code DynamicMcpService} 用 {@code HttpClientStreamableHttpTransport} 连它,
 * initialize/消息统一 POST、另用 GET 建 SSE 流。这样云电脑在平台侧只是「又一条
 * ai_mcp_server 记录」,不需要任何核心改动。
 *
 * <p><b>并发闸</b>:所有 GUI 调用串行(默认 1)。一张页面、一块屏幕,并发调
 * navigate 与 click 只会互相踩;要提并发得先做多页面隔离,不是把信号量调大。
 *
 * <p><b>workspaceKey</b>:截图要落到当前会话的 outputs/。主应用 RecordingToolCallback
 * 会在 args 里注入 {@code _workspaceKey},这里弹出来 bind 到 {@link WorkspaceContext},
 * 让 WorkspaceSandbox 的路径围栏与 tool-mcp-server 的 {@code /ws} 看到同一个目录。
 * 直连调用(不带该字段)回退配置里的共享键。
 */
@Configuration
public class McpCloudboxBootstrap
{
    private static final Logger log = LoggerFactory.getLogger(McpCloudboxBootstrap.class);

    static final String SERVER_NAME = "agent-cloudbox";
    static final String SERVER_VERSION = "1.0.0";

    private final CloudboxProperties props;

    /** agent 动作流:面板据此在画面上画「光标移过去、按下去」,见 {@link LiveActivity} */
    private final LiveActivity activity;

    /**
     * GUI 操作的并发闸。一张页面、一块屏幕,默认只放一个进来 ——
     * 并发调 navigate 与 click 只会互相踩,而不是更快。
     */
    private final java.util.concurrent.Semaphore gate;

    public McpCloudboxBootstrap(CloudboxProperties props, LiveActivity activity)
    {
        this.props = props;
        this.activity = activity;
        this.gate = new java.util.concurrent.Semaphore(Math.max(1, props.getServer().getMaxConcurrency()));
    }

    @Bean
    public HttpServletStreamableServerTransportProvider mcpTransport()
    {
        HttpServletStreamableServerTransportProvider provider =
                HttpServletStreamableServerTransportProvider.builder()
                        .mcpEndpoint(props.getServer().getEndpoint())
                        .keepAliveInterval(Duration.ofSeconds(props.getServer().getKeepAliveSeconds()))
                        .build();
        log.info("MCP transport 端点: {} (keepAlive={}s)",
                props.getServer().getEndpoint(), props.getServer().getKeepAliveSeconds());
        return provider;
    }

    @Bean
    public ServletRegistrationBean<HttpServlet> mcpServletRegistration(
            HttpServletStreamableServerTransportProvider mcpTransport)
    {
        ServletRegistrationBean<HttpServlet> registration =
                new ServletRegistrationBean<>(mcpTransport, props.getServer().getEndpoint());
        // SSE 流依赖 Servlet 异步上下文,必须开
        registration.setAsyncSupported(true);
        return registration;
    }

    @Bean
    public McpSyncServer mcpServer(HttpServletStreamableServerTransportProvider mcpTransport,
                                   List<ToolCallback> guiToolCallbacks)
    {
        List<McpServerFeatures.SyncToolSpecification> specs = guiToolCallbacks.stream()
                .map(this::toSpecification)
                .toList();
        McpSyncServer server = McpServer.sync(mcpTransport)
                .serverInfo(SERVER_NAME, SERVER_VERSION)
                .requestTimeout(Duration.ofSeconds(props.getServer().getRequestTimeoutSeconds()))
                .tools(specs)
                .build();
        log.info("云电脑 MCP server 就绪: 工具={}", specs.stream().map(s -> s.tool().name()).toList());
        return server;
    }

    private McpServerFeatures.SyncToolSpecification toSpecification(ToolCallback callback)
    {
        var definition = callback.getToolDefinition();
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name(definition.name())
                .description(definition.description())
                .inputSchema(McpJsonMapper.getDefault(), definition.inputSchema())
                .build();
        log.info("挂载云电脑工具: {}", definition.name());
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> invoke(callback, request))
                .build();
    }

    private McpSchema.CallToolResult invoke(ToolCallback callback, McpSchema.CallToolRequest request)
    {
        var args = request.arguments() == null
                ? new java.util.HashMap<String, Object>()
                : new java.util.HashMap<>(request.arguments());

        Object envelope = args.remove(WorkspaceSandbox.WORKSPACE_KEY_FIELD);
        String workspaceKey = envelope instanceof String key && !key.isBlank()
                ? key : props.getServer().getWorkspaceKey();

        // 边界前置校验:非法 key 必须在这里 fail-closed。ProjectPaths.cwd 会吞掉
        // resolveRoot 抛出的异常并回退进程 cwd(等于静默逃出沙箱),不能依赖它拒绝。
        if (!props.getServer().getWorkspaceKey().equals(workspaceKey)
                && !WorkspaceSandbox.isValidSessionId(workspaceKey))
        {
            log.warn("工具 {} 拒绝执行:非法的工作区键", callback.getToolDefinition().name());
            return error("非法的工作区键,拒绝执行");
        }

        String previousSession = WorkspaceContext.bind(workspaceKey);
        String previousWorkspace = WorkspaceContext.bindWorkspaceKey(workspaceKey);
        try
        {
            String input = toJson(args);
            String name = callback.getToolDefinition().name();
            // 记在闸里面:拿不到许可的调用根本没执行,不能在面板上画成「agent 点了一下」
            String text = withPermit(() -> {
                activity.onToolStart(name, args);
                String result = callback.call(input);
                activity.onToolDone(name, args, result);
                return result;
            });
            return McpSchema.CallToolResult.builder()
                    .addTextContent(text)
                    .isError(Boolean.FALSE)
                    .build();
        }
        catch (RuntimeException e)
        {
            log.warn("工具 {} 调用失败: {}", callback.getToolDefinition().name(), e.getMessage());
            return error(describeError(e));
        }
        finally
        {
            WorkspaceContext.restore(previousSession);
            WorkspaceContext.restoreWorkspaceKey(previousWorkspace);
        }
    }

    private static McpSchema.CallToolResult error(String message)
    {
        return McpSchema.CallToolResult.builder()
                .addTextContent(message)
                .isError(Boolean.TRUE)
                .build();
    }

    /** 超配额不排队,直接明确报错 —— 排队会吃掉 MCP client 的请求超时窗口 */
    private String withPermit(java.util.function.Supplier<String> action)
    {
        if (!gate.tryAcquire())
        {
            throw new ServiceException("云电脑正忙(并发上限 "
                    + props.getServer().getMaxConcurrency() + "),请稍后重试");
        }
        try
        {
            return action.get();
        }
        finally
        {
            gate.release();
        }
    }

    private static String toJson(java.util.Map<String, Object> arguments)
    {
        try
        {
            return McpJsonMapper.getDefault().writeValueAsString(
                    arguments == null ? java.util.Map.of() : arguments);
        }
        catch (java.io.IOException e)
        {
            throw new ServiceException("工具参数序列化失败: " + e.getMessage());
        }
    }

    private static String describeError(RuntimeException e)
    {
        if (e instanceof ServiceException serviceException)
        {
            return serviceException.getMessage();
        }
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }
}
