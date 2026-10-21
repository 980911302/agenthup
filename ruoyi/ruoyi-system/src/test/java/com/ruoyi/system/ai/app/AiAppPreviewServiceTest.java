package com.ruoyi.system.ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.mapper.AiAppMapper;
import com.ruoyi.system.tool.AiToolProperties;
import com.ruoyi.system.tool.WorkspaceScopeService;

/**
 * 应用预览:票据签发/校验、从工作区 app/dist 提供文件、路径越界与缺产物的报错。
 */
class AiAppPreviewServiceTest
{
    private static final String TICKET = "0123456789abcdef0123456789abcdef";

    private Path workspaceRoot;
    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOps;
    private AiAppMapper appMapper;
    private WorkspaceScopeService workspaceScopeService;
    private AiAppPreviewService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp(@TempDir Path tempDir)
    {
        workspaceRoot = tempDir;
        redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        appMapper = mock(AiAppMapper.class);
        workspaceScopeService = mock(WorkspaceScopeService.class);
        service = new AiAppPreviewService(redisTemplate, appMapper,
                new AppBuildDirResolver(workspaceScopeService, new AiToolProperties()));
    }

    @Test
    void issueTicketStoresBoundTicketWithTtl()
    {
        String ticket = service.issueTicket(5L, 3L);

        assertEquals(32, ticket.length());
        ArgumentCaptor<String> value = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(startsWith("ai:app:preview-ticket:"), value.capture(), eq(Duration.ofSeconds(600)));
        AiAppPreviewService.Ticket claims = JSON.parseObject(value.getValue(), AiAppPreviewService.Ticket.class);
        assertEquals(5L, claims.getAppId());
        assertEquals(3L, claims.getUserId());
        assertTrue(claims.getExpiresAt() > System.currentTimeMillis());
    }

    @Test
    void resolveServesBuiltFileWithContentType() throws Exception
    {
        stubTicket(5L);
        when(appMapper.selectAiAppById(5L)).thenReturn(app(5L, "s1", null));
        when(workspaceScopeService.resolveRoot(any(), eq("s1"), eq(false))).thenReturn(workspaceRoot);
        Path assets = Files.createDirectories(workspaceRoot.resolve("app/dist/assets"));
        Files.writeString(assets.getParent().resolve("index.html"), "<html></html>");
        Files.writeString(assets.resolve("app.js"), "console.log(1)");

        assertEquals("text/html; charset=utf-8", service.resolve(TICKET, "index.html").contentType());
        assertEquals("text/javascript; charset=utf-8", service.resolve(TICKET, "assets/app.js").contentType());
    }

    @Test
    void resolveUsesProjectWorkspaceForProjectApp() throws Exception
    {
        stubTicket(5L);
        when(appMapper.selectAiAppById(5L)).thenReturn(app(5L, null, 9L));
        when(workspaceScopeService.resolveProjectRoot(any(), eq(9L), eq(false))).thenReturn(workspaceRoot);
        Files.createDirectories(workspaceRoot.resolve("app/dist"));
        Files.writeString(workspaceRoot.resolve("app/dist/index.html"), "<html></html>");

        service.resolve(TICKET, "index.html");

        verify(workspaceScopeService).resolveProjectRoot(any(), eq(9L), eq(false));
        verify(workspaceScopeService, never()).resolveRoot(any(), any(), anyBoolean());
    }

    @Test
    void resolveRejectsUnknownOrExpiredTicket()
    {
        when(valueOps.get(anyString())).thenReturn(null);

        ServiceException e = assertThrows(ServiceException.class, () -> service.resolve(TICKET, "index.html"));
        assertTrue(e.getMessage().contains("票据"), e.getMessage());
    }

    @Test
    void resolveUsesRemoteWorkspaceBytesWhenConfigured() throws Exception
    {
        stubTicket(5L);
        when(appMapper.selectAiAppById(5L)).thenReturn(app(5L, "s1", null));
        AppWorkspaceService gateway = mock(AppWorkspaceService.class);
        when(gateway.remoteEnabled()).thenReturn(true);
        when(gateway.readPreview(any(), eq("index.html")))
                .thenReturn(new AppWorkspaceService.PreviewFile("text/html; charset=utf-8",
                        "<html>remote</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        ReflectionTestUtils.setField(service, "appWorkspaceService", gateway);

        AiAppPreviewService.PreviewFile file = service.resolve(TICKET, "index.html");

        assertNull(file.path());
        assertEquals("text/html; charset=utf-8", file.contentType());
        assertEquals("<html>remote</html>", new String(file.body(), java.nio.charset.StandardCharsets.UTF_8));
        verify(workspaceScopeService, never()).resolveRoot(any(), any(), anyBoolean());
    }

    @Test
    void resolveRejectsMissingBuildArtifact() throws Exception
    {
        stubTicket(5L);
        when(appMapper.selectAiAppById(5L)).thenReturn(app(5L, "s1", null));
        when(workspaceScopeService.resolveRoot(any(), eq("s1"), eq(false))).thenReturn(workspaceRoot);

        ServiceException e = assertThrows(ServiceException.class, () -> service.resolve(TICKET, "index.html"));
        assertTrue(e.getMessage().contains("构建产物"), e.getMessage());
    }

    @Test
    void resolveRejectsTraversalAndMissingFile() throws Exception
    {
        stubTicket(5L);
        when(appMapper.selectAiAppById(5L)).thenReturn(app(5L, "s1", null));
        when(workspaceScopeService.resolveRoot(any(), eq("s1"), eq(false))).thenReturn(workspaceRoot);
        Files.createDirectories(workspaceRoot.resolve("app/dist"));

        ServiceException traversal = assertThrows(ServiceException.class,
                () -> service.resolve(TICKET, "../../etc/passwd"));
        assertTrue(traversal.getMessage().contains("非法的预览路径"), traversal.getMessage());

        ServiceException missing = assertThrows(ServiceException.class,
                () -> service.resolve(TICKET, "nope.html"));
        assertTrue(missing.getMessage().contains("不存在"), missing.getMessage());
    }

    private void stubTicket(long appId)
    {
        AiAppPreviewService.Ticket claims =
                new AiAppPreviewService.Ticket(appId, 3L, System.currentTimeMillis() + 60_000);
        when(valueOps.get(anyString())).thenReturn(JSON.toJSONString(claims));
    }

    private static AiApp app(Long appId, String sessionId, Long projectId)
    {
        AiApp app = new AiApp();
        app.setAppId(appId);
        app.setSessionId(sessionId);
        app.setProjectId(projectId);
        return app;
    }
}
