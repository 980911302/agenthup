package com.ruoyi.system.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.ai.app.AiAppPublishProperties;
import com.ruoyi.system.ai.app.AppBuildDirResolver;
import com.ruoyi.system.ai.app.AppWorkspaceService;
import com.ruoyi.system.ai.appdata.AppDataService;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.domain.AiAppPublish;
import com.ruoyi.system.mapper.AiAppMapper;
import com.ruoyi.system.mapper.AiAppPublishMapper;
import com.ruoyi.system.service.IAiAppPublishService.PublishedFile;

/**
 * 应用发布:域名规则、配额与占用、整目录替换(旧文件不残留)、失败不打坏线上站点、
 * 下线清理、按 Host 反查静态文件,以及发布后从网关探测的结论落账。
 */
class AiAppPublishServiceImplTest
{
    private static final Long APP_ID = 7L;

    private static final Long USER_ID = 3L;

    private Path publishRoot;

    private AiAppMapper appMapper;

    private AiAppPublishMapper publishMapper;

    private AiAppPublishProperties properties;

    private AppBuildDirResolver buildDirResolver;

    private AiAppPublishServiceImpl service;

    @BeforeEach
    void setUp(@TempDir Path tempDir)
    {
        publishRoot = tempDir.resolve("published");
        appMapper = mock(AiAppMapper.class);
        publishMapper = mock(AiAppPublishMapper.class);
        properties = new AiAppPublishProperties();
        properties.setEnabled(true);
        properties.setRoot(publishRoot.toString());
        properties.setDomainSuffix("zhanglinlin.top");
        properties.setVerifyEnabled(false);
        properties.setMaxPerUser(5);
        buildDirResolver = mock(AppBuildDirResolver.class);
        // 发布时会给存量应用补建公开只读角色;这里不连 PG,给个 mock 即可
        // (补建失败本就不挡发布,所以 mock 的默认空实现不影响任何断言)
        service = new AiAppPublishServiceImpl(appMapper, publishMapper, properties, buildDirResolver,
                mock(AppDataService.class));
        when(appMapper.selectAiAppById(APP_ID)).thenReturn(ownedApp());
    }

    // ==================== 域名规则 ====================

    @Test
    void rejectsChineseDomainWithActionableMessage()
    {
        ServiceException e = assertThrows(ServiceException.class,
                () -> service.publish(APP_ID, USER_ID, "alice", "家庭记账"));
        assertTrue(e.getMessage().contains("不能用中文"), e.getMessage());
    }

    @Test
    void rejectsReservedShortAndMalformedDomains()
    {
        assertTrue(assertThrows(ServiceException.class,
                () -> service.publish(APP_ID, USER_ID, "alice", "www")).getMessage().contains("保留域名"));
        assertTrue(assertThrows(ServiceException.class,
                () -> service.publish(APP_ID, USER_ID, "alice", "ab")).getMessage().contains("长度"));
        assertTrue(assertThrows(ServiceException.class,
                () -> service.publish(APP_ID, USER_ID, "alice", "-abc")).getMessage().contains("连字符"));
        assertTrue(assertThrows(ServiceException.class,
                () -> service.publish(APP_ID, USER_ID, "alice", "my_notes")).getMessage().contains("小写字母"));
        assertTrue(assertThrows(ServiceException.class,
                () -> service.publish(APP_ID, USER_ID, "alice", "demo.example.com")).getMessage().contains("子域名"));
        assertTrue(assertThrows(ServiceException.class,
                () -> service.publish(APP_ID, USER_ID, "alice", "zhanglinlin.top")).getMessage().contains("根域名"));
    }

    @Test
    void rejectsDomainAlreadyTakenByAnotherApp()
    {
        AiAppPublish occupied = record(9L, "my-notes.zhanglinlin.top", "SUCCEEDED");
        when(publishMapper.selectByDomain("my-notes.zhanglinlin.top")).thenReturn(occupied);

        ServiceException e = assertThrows(ServiceException.class,
                () -> service.publish(APP_ID, USER_ID, "alice", "my-notes"));
        assertTrue(e.getMessage().contains("已被占用"), e.getMessage());
    }

    @Test
    void rejectsWhenUserQuotaReached()
    {
        properties.setMaxPerUser(2);
        when(publishMapper.countByOwner(USER_ID)).thenReturn(2);

        ServiceException e = assertThrows(ServiceException.class,
                () -> service.publish(APP_ID, USER_ID, "alice", "my-notes"));
        assertTrue(e.getMessage().contains("上限"), e.getMessage());
    }

    @Test
    void rejectsWhenAppNotOwnedOrNotBuilt()
    {
        when(appMapper.selectAiAppById(APP_ID)).thenReturn(null);
        assertTrue(assertThrows(ServiceException.class,
                () -> service.publish(APP_ID, USER_ID, "alice", "my-notes")).getMessage().contains("无权访问"));

        when(appMapper.selectAiAppById(APP_ID)).thenReturn(ownedApp());
        when(buildDirResolver.resolveBuildDir(any())).thenThrow(new ServiceException("应用还没有构建产物"));
        assertTrue(assertThrows(ServiceException.class,
                () -> service.publish(APP_ID, USER_ID, "alice", "my-notes")).getMessage().contains("构建产物"));
    }

    @Test
    void publishesFromRemoteStagedBuildDir(@TempDir Path staged) throws IOException
    {
        Files.writeString(staged.resolve("index.html"), "<html>remote</html>");
        AppWorkspaceService gateway = mock(AppWorkspaceService.class);
        when(gateway.remoteEnabled()).thenReturn(true);
        when(gateway.stageBuildDir(any())).thenReturn(staged);
        when(gateway.readVersionFile(any())).thenReturn(null);
        ReflectionTestUtils.setField(service, "appWorkspaceService", gateway);

        AiAppPublish record = service.publish(APP_ID, USER_ID, "alice", "my-notes");

        assertEquals("SUCCEEDED", record.getStatus());
        assertTrue(Files.isRegularFile(publishRoot.resolve("my-notes.zhanglinlin.top/index.html")));
        verify(buildDirResolver, never()).resolveBuildDir(any());
        verify(gateway).stageBuildDir(any());
    }

    // ==================== 落地 ====================

    @Test
    void publishesDistAndReplacesWholeDirectory(@TempDir Path workspace) throws IOException
    {
        Path dist = dist(workspace, "index.html", "assets/app.js");
        Path appDir = appDir(workspace, "1.2.3");
        when(buildDirResolver.resolveBuildDir(any())).thenReturn(dist);
        when(buildDirResolver.resolveAppDir(any())).thenReturn(appDir);
        // 上一版留下的文件必须被清掉(整目录替换,而不是增量覆盖)
        Path target = publishRoot.resolve("my-notes.zhanglinlin.top");
        Files.createDirectories(target);
        Files.writeString(target.resolve("stale-chunk.js"), "old");

        AiAppPublish record = service.publish(APP_ID, USER_ID, "alice", "https://My-Notes.Zhanglinlin.TOP/");

        assertEquals("my-notes.zhanglinlin.top", record.getDomain());
        assertEquals("my-notes", record.getSubdomain());
        assertEquals("SUCCEEDED", record.getStatus());
        assertEquals("https://my-notes.zhanglinlin.top/", record.getEntryUrl());
        assertEquals("my-notes.zhanglinlin.top", record.getRootPath());
        assertEquals("1.2.3", record.getAppVersion());
        assertEquals(2, record.getFileCount());
        assertTrue(record.getTotalBytes() > 0);
        assertEquals("SKIPPED", record.getVerifyStatus());
        assertTrue(Files.isRegularFile(target.resolve("index.html")));
        assertTrue(Files.isRegularFile(target.resolve("assets/app.js")));
        assertFalse(Files.exists(target.resolve("stale-chunk.js")), "旧文件应被整目录替换清掉");
        verify(publishMapper).insertAiAppPublish(any(AiAppPublish.class));
    }

    @Test
    void republishToAnotherDomainReleasesOldDirectory(@TempDir Path workspace) throws IOException
    {
        when(buildDirResolver.resolveBuildDir(any())).thenReturn(dist(workspace, "index.html"));
        Path oldDir = publishRoot.resolve("old-name.zhanglinlin.top");
        Files.createDirectories(oldDir);
        Files.writeString(oldDir.resolve("index.html"), "old");
        when(publishMapper.selectByAppId(APP_ID)).thenReturn(record(APP_ID, "old-name.zhanglinlin.top", "SUCCEEDED"));

        AiAppPublish record = service.publish(APP_ID, USER_ID, "alice", "new-name");

        assertEquals("new-name.zhanglinlin.top", record.getDomain());
        assertTrue(Files.isRegularFile(publishRoot.resolve("new-name.zhanglinlin.top/index.html")));
        assertFalse(Files.exists(oldDir), "换域名后旧目录应被删除");
        // 落账 + 回写探测结论各一次
        verify(publishMapper, atLeastOnce()).updateByAppId(any(AiAppPublish.class));
    }

    @Test
    void keepsOldSiteAndMarksFailedWhenCopyFails(@TempDir Path workspace) throws IOException
    {
        Path dist = dist(workspace, "index.html");
        // 产物里有符号链接:发布必须拒绝(并保持旧站点不变)
        Files.createSymbolicLink(dist.resolve("link.js"), dist.resolve("index.html"));
        when(buildDirResolver.resolveBuildDir(any())).thenReturn(dist);
        Path target = publishRoot.resolve("my-notes.zhanglinlin.top");
        Files.createDirectories(target);
        Files.writeString(target.resolve("index.html"), "live-version");
        when(publishMapper.selectByAppId(APP_ID)).thenReturn(record(APP_ID, "my-notes.zhanglinlin.top", "SUCCEEDED"));

        assertThrows(ServiceException.class, () -> service.publish(APP_ID, USER_ID, "alice", "my-notes"));

        assertEquals("live-version", Files.readString(target.resolve("index.html")), "失败时线上站点必须保持原样");
        verify(publishMapper, atLeastOnce()).updateByAppId(any(AiAppPublish.class));
    }

    @Test
    void unpublishDeletesRecordAndDirectory() throws IOException
    {
        Path target = publishRoot.resolve("my-notes.zhanglinlin.top");
        Files.createDirectories(target);
        Files.writeString(target.resolve("index.html"), "x");
        when(publishMapper.selectByAppId(APP_ID)).thenReturn(record(APP_ID, "my-notes.zhanglinlin.top", "SUCCEEDED"));

        AiAppPublish removed = service.unpublish(APP_ID, USER_ID, "alice");

        assertEquals("my-notes.zhanglinlin.top", removed.getDomain());
        assertFalse(Files.exists(target), "下线要删发布目录");
        verify(publishMapper).deleteByAppId(APP_ID);
    }

    @Test
    void unpublishWithoutRecordFails()
    {
        when(publishMapper.selectByAppId(APP_ID)).thenReturn(null);
        assertTrue(assertThrows(ServiceException.class,
                () -> service.unpublish(APP_ID, USER_ID, "alice")).getMessage().contains("还没有发布"));
    }

    // ==================== 静态服务 ====================

    @Test
    void servesPublishedSiteByHost() throws IOException
    {
        Path target = publishRoot.resolve("my-notes.zhanglinlin.top");
        Files.createDirectories(target.resolve("assets"));
        Files.writeString(target.resolve("index.html"), "<html>hi</html>");
        Files.writeString(target.resolve("assets/app-abc123.js"), "console.log(1)");
        when(publishMapper.selectByDomain("my-notes.zhanglinlin.top"))
                .thenReturn(record(APP_ID, "my-notes.zhanglinlin.top", "SUCCEEDED"));

        PublishedFile asset = service.resolvePublishedFile("my-notes.zhanglinlin.top:443", "/assets/app-abc123.js");
        assertNotNull(asset);
        assertEquals("text/javascript; charset=utf-8", asset.contentType());
        assertTrue(asset.immutable(), "assets 下的哈希资源应长缓存");

        PublishedFile index = service.resolvePublishedFile("my-notes.zhanglinlin.top", "");
        assertNotNull(index);
        assertEquals("text/html; charset=utf-8", index.contentType());
        assertFalse(index.immutable(), "index.html 不能长缓存");

        // 无扩展名的深链回落到 index.html(SPA),带扩展名的缺失资源老实 404
        assertNotNull(service.resolvePublishedFile("my-notes.zhanglinlin.top", "/orders/42"));
        assertNull(service.resolvePublishedFile("my-notes.zhanglinlin.top", "/assets/missing.js"));

        // 没发布过的域名 / 根域名 / 别的后缀:都不命中
        assertNull(service.resolvePublishedFile("not-published.zhanglinlin.top", "/"));
        assertNull(service.resolvePublishedFile("zhanglinlin.top", "/"));
        assertNull(service.resolvePublishedFile("my-notes.example.com", "/"));
    }

    @Test
    void rejectsTraversalOnPublishedSite() throws IOException
    {
        Path target = publishRoot.resolve("my-notes.zhanglinlin.top");
        Files.createDirectories(target);
        Files.writeString(target.resolve("index.html"), "x");
        when(publishMapper.selectByDomain("my-notes.zhanglinlin.top"))
                .thenReturn(record(APP_ID, "my-notes.zhanglinlin.top", "SUCCEEDED"));

        assertThrows(ServiceException.class,
                () -> service.resolvePublishedFile("my-notes.zhanglinlin.top", "../../../../etc/passwd"));
    }

    @Test
    void returnsNullWhenPublishDisabled()
    {
        properties.setEnabled(false);
        assertNull(service.resolvePublishedFile("my-notes.zhanglinlin.top", "/"));
        assertTrue(assertThrows(ServiceException.class,
                () -> service.publish(APP_ID, USER_ID, "alice", "my-notes")).getMessage().contains("未启用"));
    }

    @Test
    void listBackfillOnlyForOwner()
    {
        when(publishMapper.selectByOwner(USER_ID))
                .thenReturn(List.of(record(APP_ID, "my-notes.zhanglinlin.top", "SUCCEEDED")));
        AiApp mine = ownedApp();
        AiApp other = ownedApp();
        other.setAppId(99L);

        service.attachPublishInfo(List.of(mine, other), USER_ID);

        assertNotNull(mine.getPublish());
        assertNull(other.getPublish());
        verify(publishMapper).selectByOwner(USER_ID);
    }

    // ==================== 网关探测 ====================

    @Test
    void recordsVerifyFailureFromGateway(@TempDir Path workspace) throws IOException
    {
        when(buildDirResolver.resolveBuildDir(any())).thenReturn(dist(workspace, "index.html"));
        withGatewayStub("HTTP/1.1 500 Internal Server Error");

        AiAppPublish record = service.publish(APP_ID, USER_ID, "alice", "my-notes");

        assertEquals("FAILED", record.getVerifyStatus());
        assertTrue(record.getMessage().contains("500"), record.getMessage());
    }

    @Test
    void recordsVerifySuccessFromGateway(@TempDir Path workspace) throws IOException
    {
        when(buildDirResolver.resolveBuildDir(any())).thenReturn(dist(workspace, "index.html"));
        withGatewayStub("HTTP/1.1 200 OK");

        AiAppPublish record = service.publish(APP_ID, USER_ID, "alice", "my-notes");

        assertEquals("OK", record.getVerifyStatus());
        assertEquals("", record.getMessage());
    }

    // ==================== 辅助 ====================

    private AiApp ownedApp()
    {
        AiApp app = new AiApp();
        app.setAppId(APP_ID);
        app.setAppName("家庭记账");
        app.setOwnerUserId(USER_ID);
        app.setSessionId("s1");
        return app;
    }

    private AiAppPublish record(Long appId, String domain, String status)
    {
        AiAppPublish record = new AiAppPublish();
        record.setAppId(appId);
        record.setOwnerUserId(USER_ID);
        record.setDomain(domain);
        record.setSubdomain(domain.substring(0, domain.indexOf('.')));
        record.setStatus(status);
        record.setRootPath(domain);
        return record;
    }

    private Path dist(Path workspace, String... files) throws IOException
    {
        Path dist = workspace.resolve("app/dist");
        Files.createDirectories(dist);
        for (String file : files)
        {
            Path target = dist.resolve(file);
            Files.createDirectories(target.getParent());
            Files.writeString(target, "content of " + file);
        }
        return dist;
    }

    private Path appDir(Path workspace, String version) throws IOException
    {
        Path appDir = workspace.resolve("app");
        Files.createDirectories(appDir);
        Files.writeString(appDir.resolve("version.json"), "{\"version\":\"" + version + "\"}");
        return appDir;
    }

    /** 起一个最小网关桩:应答固定状态行,用于验证探测结论落账 */
    private void withGatewayStub(String statusLine) throws IOException
    {
        ServerSocket server = new ServerSocket(0);
        Thread thread = new Thread(() ->
        {
            try (Socket socket = server.accept())
            {
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
                String line;
                while ((line = reader.readLine()) != null && !line.isEmpty())
                {
                    // 读掉请求头再应答,避免客户端写请求时被重置
                }
                OutputStream out = socket.getOutputStream();
                out.write((statusLine + "\r\nContent-Type: text/html\r\nContent-Length: 2\r\n\r\nok")
                        .getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
            }
            catch (IOException ignored)
            {
                // 测试结束/连接被关:无需处理
            }
        });
        thread.setDaemon(true);
        thread.start();
        properties.setVerifyEnabled(true);
        properties.setVerifyBaseUrl("http://127.0.0.1:" + server.getLocalPort());
    }
}
