package com.ruoyi.system.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.ai.app.AiAppAssistantService;
import com.ruoyi.system.ai.app.AiAppOpenResult;
import com.ruoyi.system.ai.app.AiAppPreviewService;
import com.ruoyi.system.ai.app.AppWorkspaceService;
import com.ruoyi.system.ai.appdata.AppDataProperties;
import com.ruoyi.system.ai.appdata.AppDataService;
import com.ruoyi.system.ai.appdata.AppDataToken;
import com.ruoyi.system.ai.session.SessionAccessGuard;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.domain.AiAppTemplate;
import com.ruoyi.system.domain.AiChatSession;
import com.ruoyi.system.mapper.AiAppMapper;
import com.ruoyi.system.service.IAiAppPublishService;
import com.ruoyi.system.service.IAiAppTemplateService;
import com.ruoyi.system.tool.AiToolProperties;
import com.ruoyi.system.tool.WorkspaceScopeService;

/**
 * 应用解析与创建语义(不依赖数据库):
 * 会话/项目绑定命中直接复用;未命中用默认模版创建 —— 绑定归属、脚手架解包、
 * 运行期配置、失败补偿。
 */
class AiAppServiceImplTest
{
    private static final long USER_ID = 3L;
    private static final String SESSION_ID = "s1";

    private Path workspaceRoot;
    private AiAppMapper appMapper;
    private SessionAccessGuard sessionAccessGuard;
    private IAiAppTemplateService templateService;
    private AppDataService appDataService;
    private AppDataProperties appDataProperties;
    private AiAppPreviewService aiAppPreviewService;
    private AiAppAssistantService aiAppAssistantService;
    private IAiAppPublishService aiAppPublishService;
    private WorkspaceScopeService workspaceScopeService;
    private AiAppServiceImpl service;

    @BeforeEach
    void setUp(@TempDir Path tempDir) throws IOException
    {
        this.workspaceRoot = tempDir;
        appMapper = mock(AiAppMapper.class);
        sessionAccessGuard = mock(SessionAccessGuard.class);
        templateService = mock(IAiAppTemplateService.class);
        appDataService = mock(AppDataService.class);
        appDataProperties = new AppDataProperties();
        appDataProperties.setPublicUrl("/app-data");
        aiAppPreviewService = mock(AiAppPreviewService.class);
        workspaceScopeService = mock(WorkspaceScopeService.class);
        aiAppAssistantService = mock(AiAppAssistantService.class);
        aiAppPublishService = mock(IAiAppPublishService.class);

        service = new AiAppServiceImpl();
        ReflectionTestUtils.setField(service, "aiAppMapper", appMapper);
        ReflectionTestUtils.setField(service, "sessionAccessGuard", sessionAccessGuard);
        ReflectionTestUtils.setField(service, "aiAppTemplateService", templateService);
        ReflectionTestUtils.setField(service, "appDataService", appDataService);
        ReflectionTestUtils.setField(service, "appDataProperties", appDataProperties);
        ReflectionTestUtils.setField(service, "aiAppPreviewService", aiAppPreviewService);
        ReflectionTestUtils.setField(service, "workspaceScopeService", workspaceScopeService);
        ReflectionTestUtils.setField(service, "aiAppAssistantService", aiAppAssistantService);
        ReflectionTestUtils.setField(service, "aiAppPublishService", aiAppPublishService);
        ReflectionTestUtils.setField(service, "aiToolProperties", new AiToolProperties());
    }

    @Test
    void returnsExistingSessionBindingWithoutCreating() throws Exception
    {
        when(sessionAccessGuard.requireOwned(SESSION_ID, USER_ID, false)).thenReturn(session(null, "考勤系统"));
        AiApp bound = app(5L);
        when(appMapper.selectAiAppBySessionId(SESSION_ID)).thenReturn(bound);

        AiApp resolved = service.resolveForSession(SESSION_ID, USER_ID, "alice", false);

        assertEquals(5L, resolved.getAppId());
        verify(templateService, never()).selectDefaultTemplate();
        verify(appMapper, never()).insertAiApp(any());
        verify(appDataService, never()).provision(any(Long.class));
    }

    @Test
    void returnsExistingProjectBindingForProjectSession() throws Exception
    {
        when(sessionAccessGuard.requireOwned(SESSION_ID, USER_ID, false)).thenReturn(session(9L, "考勤系统"));
        when(appMapper.selectAiAppByProjectId(9L)).thenReturn(app(5L));

        AiApp resolved = service.resolveForSession(SESSION_ID, USER_ID, "alice", false);

        assertEquals(5L, resolved.getAppId());
        verify(appMapper, never()).selectAiAppBySessionId(any());
        verify(appMapper, never()).insertAiApp(any());
    }

    @Test
    void createsAndBindsToSessionWithDefaultTemplate() throws Exception
    {
        byte[] packageBytes = templateZip();
        stubCreation(packageBytes);

        AiApp resolved = service.resolveForSession(SESSION_ID, USER_ID, "alice", false);

        assertEquals(42L, resolved.getAppId());
        ArgumentCaptor<AiApp> captor = ArgumentCaptor.forClass(AiApp.class);
        verify(appMapper).insertAiApp(captor.capture());
        AiApp row = captor.getValue();
        assertEquals(SESSION_ID, row.getSessionId());
        assertNull(row.getProjectId());
        assertEquals("考勤系统", row.getAppName());
        assertEquals(USER_ID, row.getOwnerUserId());
        assertEquals("react-app", row.getTemplateCode());
        assertEquals("1.0.0", row.getTemplateVersion());

        verify(appDataService).provision(42L);
        Path appDir = workspaceRoot.resolve("app");
        assertTrue(Files.exists(appDir.resolve("index.html")), "脚手架应解包到工作区 app/");
        assertTrue(Files.exists(appDir.resolve("AGENTS.md")));
        String config = Files.readString(appDir.resolve("agenthub.app.json"));
        assertTrue(config.contains("\"42\""), config);
        assertTrue(config.contains("react-app"), config);
    }

    @Test
    void createsAppThroughRemoteWorkspaceWhenExecToolsAreRemote() throws Exception
    {
        stubDefaultTemplateAndPackage();
        mockInsertAssignsId(42L);
        AppWorkspaceService gateway = mock(AppWorkspaceService.class);
        when(gateway.remoteEnabled()).thenReturn(true);
        ReflectionTestUtils.setField(service, "appWorkspaceService", gateway);

        service.resolveForSession(SESSION_ID, USER_ID, "alice", false);

        verify(gateway).installTemplate(any(AiApp.class), any(byte[].class), any(byte[].class));
        // 远端分支不能再往主应用本地磁盘写模板
        verify(workspaceScopeService, never()).resolveRoot(any(), any(), anyBoolean());
    }

    @Test
    void createsAndBindsToProjectForProjectSession() throws Exception
    {
        when(sessionAccessGuard.requireOwned(SESSION_ID, USER_ID, false)).thenReturn(session(9L, "考勤系统"));
        when(appMapper.selectAiAppByProjectId(9L)).thenReturn(null);
        when(templateService.selectDefaultTemplate()).thenReturn(defaultTemplate());
        when(templateService.readPackage(7L)).thenReturn(templateZip());
        when(workspaceScopeService.resolveRoot(any(), any(), anyBoolean())).thenReturn(workspaceRoot);
        mockInsertAssignsId(42L);

        service.resolveForSession(SESSION_ID, USER_ID, "alice", false);

        ArgumentCaptor<AiApp> captor = ArgumentCaptor.forClass(AiApp.class);
        verify(appMapper).insertAiApp(captor.capture());
        assertEquals(9L, captor.getValue().getProjectId());
        assertNull(captor.getValue().getSessionId());
    }

    @Test
    void failsFastWhenNoDefaultTemplate()
    {
        when(sessionAccessGuard.requireOwned(SESSION_ID, USER_ID, false)).thenReturn(session(null, "考勤系统"));
        when(appMapper.selectAiAppBySessionId(SESSION_ID)).thenReturn(null);
        when(templateService.selectDefaultTemplate()).thenReturn(null);

        ServiceException e = assertThrows(ServiceException.class,
                () -> service.resolveForSession(SESSION_ID, USER_ID, "alice", false));
        assertTrue(e.getMessage().contains("默认应用模版"), e.getMessage());
        verify(appMapper, never()).insertAiApp(any());
        verify(appDataService, never()).provision(any(Long.class));
    }

    @Test
    void keepsExistingAppFilesAndRewritesConfig() throws Exception
    {
        Path appDir = workspaceRoot.resolve("app");
        Files.createDirectories(appDir);
        Files.writeString(appDir.resolve("index.html"), "旧页面");

        stubCreation(templateZip());

        service.resolveForSession(SESSION_ID, USER_ID, "alice", false);

        assertEquals("旧页面", Files.readString(appDir.resolve("index.html")), "已有应用文件不应被覆盖");
        assertTrue(Files.readString(appDir.resolve("agenthub.app.json")).contains("\"42\""));
    }

    @Test
    void rollsBackRowWhenProvisionFails() throws Exception
    {
        stubDefaultTemplateAndPackage();
        mockInsertAssignsId(42L);
        when(workspaceScopeService.resolveRoot(any(), any(), anyBoolean())).thenReturn(workspaceRoot);
        doAnswer(invocation -> {
            throw new ServiceException("应用数据层未启用");
        }).when(appDataService).provision(42L);

        assertThrows(ServiceException.class,
                () -> service.resolveForSession(SESSION_ID, USER_ID, "alice", false));

        verify(appMapper).deletePhysicalById(42L);
    }

    @Test
    void rejectsZipSlipEntryAndNeverWritesOutsideAppDir() throws Exception
    {
        byte[] malicious = zipOf(Map.of(
                "agenthub.template.json", "{\"code\":\"react-app\",\"version\":\"1.0.0\"}",
                "index.html", "<html></html>",
                "AGENTS.md", "# 约定",
                "../evil.txt", "boom"));
        stubCreation(malicious);

        assertThrows(ServiceException.class,
                () -> service.resolveForSession(SESSION_ID, USER_ID, "alice", false));

        assertFalse(Files.exists(workspaceRoot.resolve("evil.txt")), "越界文件绝不能落盘");
        verify(appMapper).deletePhysicalById(42L);
    }

    @Test
    void openAppReturnsTokenAndEntryPathForOwner()
    {
        AiApp bound = app(5L);
        bound.setOwnerUserId(USER_ID);
        bound.setAppName("考勤系统");
        when(appMapper.selectAiAppById(5L)).thenReturn(bound);
        when(appDataService.mintToken(5L, USER_ID, "preview")).thenReturn(new AppDataToken("jwt-token", 1790000000L));
        when(aiAppPreviewService.issueTicket(5L, USER_ID)).thenReturn("0123456789abcdef0123456789abcdef");

        AiAppOpenResult result = service.openApp(5L, USER_ID);

        assertEquals(5L, result.appId());
        assertEquals("考勤系统", result.appName());
        assertEquals("jwt-token", result.appToken());
        assertEquals("/app-data", result.apiBase());
        assertEquals("app_5", result.profile());
        assertEquals(1790000000L, result.expiresAt());
        assertEquals("/ai/app/preview/0123456789abcdef0123456789abcdef/index.html", result.entryPath());
    }

    @Test
    void openAppIncludesAssistantContextWhenAppHasOne()
    {
        AiApp bound = app(5L);
        bound.setOwnerUserId(USER_ID);
        bound.setAppName("考勤系统");
        bound.setRuntimeAgentId(77L);
        when(appMapper.selectAiAppById(5L)).thenReturn(bound);
        when(appDataService.mintToken(5L, USER_ID, "preview")).thenReturn(new AppDataToken("jwt-token", 1790000000L));
        when(aiAppPreviewService.issueTicket(5L, USER_ID)).thenReturn("0123456789abcdef0123456789abcdef");
        when(aiAppAssistantService.prepare(eq(bound), eq(USER_ID), any(), eq(true)))
                .thenReturn(new AiAppAssistantService.AssistantContext(
                        5L, 77L, "考勤系统 · 应用助手", "打卡用", "\uD83D\uDCCB", 900L, "app_runtime_preview"));

        AiAppOpenResult result = service.openApp(5L, USER_ID);

        assertNotNull(result.assistant());
        assertEquals(77L, result.assistant().agentId());
        assertEquals(900L, result.assistant().projectId());
        assertEquals("app_runtime_preview", result.assistant().sessionType());
    }

    /** 助手是增强能力:解析失败只让浮窗不出现,不能连「打开应用」一起失败。 */
    @Test
    void openAppStaysUsableWhenAssistantResolutionFails()
    {
        AiApp bound = app(5L);
        bound.setOwnerUserId(USER_ID);
        bound.setRuntimeAgentId(77L);
        when(appMapper.selectAiAppById(5L)).thenReturn(bound);
        when(appDataService.mintToken(5L, USER_ID, "preview")).thenReturn(new AppDataToken("jwt-token", 1790000000L));
        when(aiAppPreviewService.issueTicket(5L, USER_ID)).thenReturn("0123456789abcdef0123456789abcdef");
        when(aiAppAssistantService.prepare(any(), anyLong(), any(), anyBoolean()))
                .thenThrow(new ServiceException("应用助手关联异常: appId=5"));

        AiAppOpenResult result = service.openApp(5L, USER_ID);

        assertNull(result.assistant());
        assertEquals("jwt-token", result.appToken());
    }

    /**
     * 非归属人也能打开(同平台已登录即可,靠分享链接传播)。
     *
     * <p>关键点:令牌必须按**调用者**签发(这里 userId=4),用途是 release 而不是
     * preview,owner 标记为 false —— 界面据此隐藏发布等搭建侧动作。
     */
    @Test
    void nonOwnerCanOpenWithReleaseTokenAndOwnAssistant()
    {
        long other = 4L;
        AiApp bound = app(5L);
        bound.setOwnerUserId(USER_ID);
        bound.setRuntimeAgentId(77L);
        when(appMapper.selectAiAppById(5L)).thenReturn(bound);
        when(appDataService.mintToken(5L, other, "release"))
                .thenReturn(new AppDataToken("other-token", 1790000000L));
        when(aiAppPreviewService.issueTicket(5L, other)).thenReturn("0123456789abcdef0123456789abcdef");
        when(aiAppAssistantService.prepare(eq(bound), eq(other), any(), eq(true)))
                .thenReturn(new AiAppAssistantService.AssistantContext(
                        5L, 77L, "应用助手", "d", null, 901L, "app_runtime_preview"));

        AiAppOpenResult result = service.openApp(5L, other);

        assertEquals("other-token", result.appToken(), "令牌必须按调用者签发");
        assertFalse(result.owner(), "非归属人不能被标成归属人");
        assertNotNull(result.assistant());
        assertEquals(901L, result.assistant().projectId(), "助手运行项目按调用者解析");
    }

    @Test
    void rejectsOpenForMissingApp()
    {
        when(appMapper.selectAiAppById(9L)).thenReturn(null);
        assertThrows(ServiceException.class, () -> service.openApp(9L, USER_ID));
        verify(appDataService, never()).mintToken(anyLong(), anyLong(), any());
        verify(aiAppPreviewService, never()).issueTicket(anyLong(), anyLong());
    }

    // ==================== 级联删除(会话/项目被删) ====================

    @Test
    void deletingSessionCascadesAppSpaceAssistantAndRow()
    {
        AiApp bound = app(5L);
        when(appMapper.selectAiAppBySessionId(SESSION_ID)).thenReturn(bound);

        service.deleteAppBoundToSession(SESSION_ID);

        verify(aiAppAssistantService).removeForDeletedApp(bound);
        verify(aiAppPublishService).unpublishForDeletedApp(5L);
        verify(appDataService).dropAppData(5L);
        verify(appMapper).deletePhysicalById(5L);
    }

    @Test
    void cascadeIsNoopWhenSessionHasNoApp()
    {
        when(appMapper.selectAiAppBySessionId(SESSION_ID)).thenReturn(null);

        service.deleteAppBoundToSession(SESSION_ID);

        verify(appDataService, never()).dropAppData(anyLong());
        verify(appMapper, never()).deletePhysicalById(anyLong());
        verify(aiAppAssistantService, never()).removeForDeletedApp(any());
    }

    /**
     * 中间一步失败不能挡住应用行删除。
     *
     * <p>否则会留下「打不开、也删不掉」的僵尸应用:数据空间已经没了,
     * 行还在,唯一键继续占着那个会话,用户再也没法为它重建应用。
     */
    @Test
    void cascadeStillDeletesAppRowWhenSpaceDropFails()
    {
        AiApp bound = app(5L);
        when(appMapper.selectAiAppBySessionId(SESSION_ID)).thenReturn(bound);
        doThrow(new RuntimeException("pg down")).when(appDataService).dropAppData(5L);

        service.deleteAppBoundToSession(SESSION_ID);

        verify(appMapper).deletePhysicalById(5L);
    }

    /** 项目绑定的应用 session_id 为空,只能靠项目删除路径清理。 */
    @Test
    void deletingProjectCascadesProjectBoundApp()
    {
        AiApp bound = app(5L);
        when(appMapper.selectAiAppByProjectId(9L)).thenReturn(bound);

        service.deleteAppBoundToProject(9L);

        verify(appDataService).dropAppData(5L);
        verify(appMapper).deletePhysicalById(5L);
    }

    @Test
    void selectBoundAppReturnsAppOrNull() throws Exception
    {
        // 会话不存在(新对话未发送)→ null,不报错
        when(sessionAccessGuard.requireOwnedIfExists("missing", USER_ID, false)).thenReturn(null);
        assertNull(service.selectBoundApp("missing", USER_ID));

        // 会话挂项目 → 查项目绑定
        when(sessionAccessGuard.requireOwnedIfExists(SESSION_ID, USER_ID, false)).thenReturn(session(9L, "考勤系统"));
        when(appMapper.selectAiAppByProjectId(9L)).thenReturn(app(5L));
        assertEquals(5L, service.selectBoundApp(SESSION_ID, USER_ID).getAppId());
        verify(appMapper, never()).selectAiAppBySessionId(any());

        // 未绑定 → null
        when(appMapper.selectAiAppByProjectId(9L)).thenReturn(null);
        assertNull(service.selectBoundApp(SESSION_ID, USER_ID));
    }

    @Test
    void myAppListForcesOwnerCondition()
    {
        when(appMapper.selectAiAppList(any())).thenReturn(java.util.List.of());

        AiApp query = new AiApp();
        query.setOwnerUserId(999L);
        service.selectMyAppList(USER_ID, query);

        ArgumentCaptor<AiApp> captor = ArgumentCaptor.forClass(AiApp.class);
        verify(appMapper).selectAiAppList(captor.capture());
        assertEquals(USER_ID, captor.getValue().getOwnerUserId(), "列表查询必须强制归属当前用户");
    }

    // ==================== 辅助 ====================

    private void stubCreation(byte[] packageBytes) throws Exception
    {
        stubDefaultTemplateAndPackage(packageBytes);
        mockInsertAssignsId(42L);
        when(workspaceScopeService.resolveRoot(any(), any(), anyBoolean())).thenReturn(workspaceRoot);
    }

    private void stubDefaultTemplateAndPackage() throws Exception
    {
        stubDefaultTemplateAndPackage(templateZip());
    }

    private void stubDefaultTemplateAndPackage(byte[] packageBytes) throws Exception
    {
        when(sessionAccessGuard.requireOwned(SESSION_ID, USER_ID, false)).thenReturn(session(null, "考勤系统"));
        when(appMapper.selectAiAppBySessionId(SESSION_ID)).thenReturn(null);
        when(templateService.selectDefaultTemplate()).thenReturn(defaultTemplate());
        when(templateService.readPackage(7L)).thenReturn(packageBytes);
    }

    private void mockInsertAssignsId(long appId)
    {
        doAnswer(invocation -> {
            AiApp row = invocation.getArgument(0);
            row.setAppId(appId);
            return 1;
        }).when(appMapper).insertAiApp(any());
    }

    private static AiApp app(Long appId)
    {
        AiApp app = new AiApp();
        app.setAppId(appId);
        return app;
    }

    private static AiAppTemplate defaultTemplate()
    {
        AiAppTemplate template = new AiAppTemplate();
        template.setTemplateId(7L);
        template.setTemplateCode("react-app");
        template.setVersion("1.0.0");
        return template;
    }

    private static AiChatSession session(Long projectId, String title)
    {
        AiChatSession session = new AiChatSession();
        session.setSessionId(SESSION_ID);
        session.setUserId(USER_ID);
        session.setProjectId(projectId);
        session.setTitle(title);
        return session;
    }

    private static byte[] templateZip() throws IOException
    {
        return zipOf(Map.of(
                "agenthub.template.json", "{\"code\":\"react-app\",\"version\":\"1.0.0\"}",
                "index.html", "<html></html>",
                "AGENTS.md", "# 约定"));
    }

    private static byte[] zipOf(Map<String, String> entries) throws IOException
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8))
        {
            for (Map.Entry<String, String> entry : new LinkedHashMap<>(entries).entrySet())
            {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
