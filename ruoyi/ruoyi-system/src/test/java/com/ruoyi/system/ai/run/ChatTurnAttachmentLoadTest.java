package com.ruoyi.system.ai.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.ai.content.Media;
import org.springframework.util.MimeTypeUtils;

import com.ruoyi.system.ai.agent.ModelInputModalities;
import com.ruoyi.system.mapper.AiChatSessionMapper;
import com.ruoyi.system.mapper.AiProjectMapper;
import com.ruoyi.system.tool.AiToolProperties;
import com.ruoyi.system.tool.RemoteWorkspaceService;
import com.ruoyi.system.tool.WorkspaceScopeService;
import com.sun.net.httpserver.HttpServer;

/**
 * 附件装载:模态收得下的文件要真正取回字节。远端工作区(exec-tools-mode=mcp)从 /ws 代理取,
 * 本地取不到则如实记入 lostPaths —— 不许静默丢,那是「模型看不到图」事故(2026-10-24)的回归钉。
 */
class ChatTurnAttachmentLoadTest
{
    private static final ModelInputModalities IMAGE = ModelInputModalities.parse("image");

    /** 远端模式下附件从远端 /ws 取回字节 —— 本地盘没有文件也不能丢。 */
    @Test
    void 远端工作区模式下从远端取回附件字节() throws Exception
    {
        byte[] png = new byte[] {-119, 80, 78, 71, 13, 10, 26, 10, 1, 2, 3, 4};
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ws/file", exchange -> {
            byte[] body = ("{\"code\":200,\"found\":true,\"path\":\"uploads/a.png\",\"size\":" + png.length + "}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody())
            {
                out.write(body);
            }
        });
        server.createContext("/ws/download", exchange -> {
            exchange.sendResponseHeaders(200, png.length);
            try (OutputStream out = exchange.getResponseBody())
            {
                out.write(png);
            }
        });
        server.start();
        try
        {
            AiToolProperties props = new AiToolProperties();
            props.setExecToolsMode("mcp");
            props.setRemoteWorkspaceBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            ChatTurnRunner runner = runnerWithRemote(props);

            ChatTurnAttachment img = new ChatTurnAttachment("a.png", "uploads/a.png", "image/png", (long) png.length);
            ChatTurnRunner.LoadedAttachments loaded = runner.loadAttachments("sess-1", List.of(img), IMAGE);

            assertEquals(1, loaded.medias().size(), "本地盘没有文件,远端取回必须补上");
            assertEquals("image/png", loaded.medias().get(0).getMimeType().toString());
            assertTrue(loaded.deliveredPaths().contains("uploads/a.png"));
            assertTrue(loaded.lostPaths().isEmpty());
        }
        finally
        {
            server.stop(0);
        }
    }

    /** 本地模式下文件不存在:进 lostPaths,不构建 Media —— 措辞层据此说「未送达」。 */
    @Test
    void 本地模式文件不存在时记入lost() throws Exception
    {
        Path workspace = Files.createTempDirectory("chat-turn-attachment-test");
        ChatTurnRunner runner = runnerWithLocalWorkspace(workspace.toString());

        ChatTurnAttachment img = new ChatTurnAttachment("a.png", "uploads/a.png", "image/png", 12L);
        ChatTurnRunner.LoadedAttachments loaded = runner.loadAttachments("sess-1", List.of(img), IMAGE);

        assertTrue(loaded.medias().isEmpty());
        assertFalse(loaded.deliveredPaths().contains("uploads/a.png"));
        assertTrue(loaded.lostPaths().contains("uploads/a.png"));
    }

    /** 本地模式下文件存在:正常构建 Media,字节与磁盘一致。 */
    @Test
    void 本地模式文件存在时构建Media() throws Exception
    {
        Path workspace = Files.createTempDirectory("chat-turn-attachment-test");
        Path uploads = Files.createDirectories(workspace.resolve("sess-1").resolve("uploads"));
        byte[] png = new byte[] {-119, 80, 78, 71, 13, 10, 26, 10};
        Files.write(uploads.resolve("a.png"), png);
        ChatTurnRunner runner = runnerWithLocalWorkspace(workspace.toString());

        ChatTurnAttachment img = new ChatTurnAttachment("a.png", "uploads/a.png", "image/png", (long) png.length);
        ChatTurnRunner.LoadedAttachments loaded = runner.loadAttachments("sess-1", List.of(img), IMAGE);

        assertEquals(1, loaded.medias().size());
        Media media = loaded.medias().get(0);
        assertEquals("image/png", media.getMimeType().toString());
        assertEquals("a.png", media.getName());
        assertTrue(loaded.deliveredPaths().contains("uploads/a.png"));
        assertTrue(loaded.lostPaths().isEmpty());
    }

    private ChatTurnRunner runnerWithRemote(AiToolProperties props)
    {
        ChatTurnRunner runner = new ChatTurnRunner();
        setField(runner, "remoteWorkspaceService", new RemoteWorkspaceService(props));
        setField(runner, "workspaceScopeService", scopeService());
        return runner;
    }

    private ChatTurnRunner runnerWithLocalWorkspace(String workspaceRoot)
    {
        ChatTurnRunner runner = new ChatTurnRunner();
        AiToolProperties props = new AiToolProperties();
        props.setWorkspaceRoot(workspaceRoot);
        setField(runner, "toolProperties", props);
        setField(runner, "workspaceScopeService", scopeService());
        return runner;
    }

    /** 非项目会话:selectOwnedProjectIdBySessionId 返回 null,workspaceKey 即 sessionId。 */
    private WorkspaceScopeService scopeService()
    {
        AiChatSessionMapper sessionMapper = mock(AiChatSessionMapper.class);
        when(sessionMapper.selectOwnedProjectIdBySessionId(anyString())).thenReturn(null);
        return new WorkspaceScopeService(sessionMapper, mock(AiProjectMapper.class));
    }

    private static void setField(Object target, String name, Object value)
    {
        try
        {
            java.lang.reflect.Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        }
        catch (ReflectiveOperationException e)
        {
            throw new IllegalStateException(e);
        }
    }
}
