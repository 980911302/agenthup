package com.ruoyi.system.ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.tool.RemoteWorkspaceService;
import com.ruoyi.system.tool.WorkspaceScopeService;

/**
 * 远端工作区适配:模板安装/源码树/预览读文件/发布产物拉取。
 */
class AppWorkspaceServiceTest
{
    @TempDir
    Path tmp;

    private RemoteWorkspaceService remote;
    private AppWorkspaceService service;

    @BeforeEach
    void setUp()
    {
        WorkspaceScopeService scope = mock(WorkspaceScopeService.class);
        when(scope.resolveWorkspaceKey(anyString())).thenReturn("s1");
        remote = mock(RemoteWorkspaceService.class);
        when(remote.enabled()).thenReturn(true);
        service = new AppWorkspaceService(scope, remote);
    }

    private static AiApp app()
    {
        AiApp app = new AiApp();
        app.setAppId(9L);
        app.setSessionId("s1");
        app.setTemplateCode("react-app");
        app.setTemplateVersion("1.0.0");
        return app;
    }

    private static Map<String, Object> stat(boolean exists, boolean dir, long size)
    {
        return Map.of("exists", exists, "dir", dir, "size", size, "mtime", 0L);
    }

    @Test
    void installTemplateImportsOnlyWhenIndexMissingAndAlwaysWritesConfig()
    {
        when(remote.stat("s1", "app/index.html")).thenReturn(stat(false, false, 0));
        when(remote.importZip(eq("s1"), eq("app"), any(), eq(true))).thenReturn(Map.of("imported", 12));

        boolean installed = service.installTemplate(app(), new byte[] {1, 2, 3}, "{\"appId\":\"9\"}".getBytes(StandardCharsets.UTF_8));

        assertTrue(installed);
        verify(remote).importZip(eq("s1"), eq("app"), any(), eq(true));
        verify(remote).write(eq("s1"), eq("app/agenthub.app.json"), any());
    }

    @Test
    void installTemplateSkipsUnpackWhenWorkspaceAlreadyHasApp()
    {
        when(remote.stat("s1", "app/index.html")).thenReturn(stat(true, false, 10));

        boolean installed = service.installTemplate(app(), new byte[] {1}, new byte[] {2});

        assertFalse(installed);
        verify(remote, never()).importZip(anyString(), anyString(), any(), anyBoolean());
        verify(remote).write(eq("s1"), eq("app/agenthub.app.json"), any());
    }

    @Test
    void treeFlattensRemoteNodesRelativeToApp()
    {
        when(remote.stat("s1", "app")).thenReturn(stat(true, true, 0));
        Map<String, Object> file = Map.of("name", "Index.tsx", "path", "src/pages/Index.tsx",
                "type", "file", "size", 12, "children", List.of());
        Map<String, Object> pages = Map.of("name", "pages", "path", "src/pages", "type", "dir",
                "size", 0, "children", List.of(file));
        Map<String, Object> src = Map.of("name", "src", "path", "src", "type", "dir",
                "size", 0, "children", List.of(pages));
        when(remote.tree(eq("s1"), eq("app"), anyInt(), anyInt(), anyString()))
                .thenReturn(Map.of("truncated", false, "nodes", List.of(src)));

        AppWorkspaceService.SourceTree tree = service.tree(app());

        assertEquals(3, tree.entries().size());
        assertEquals("src/pages/Index.tsx", tree.entries().get(2).get("path"));
        assertEquals(true, tree.entries().get(0).get("dir"));
        assertFalse(tree.truncated());
    }

    @Test
    void readPreviewDownloadsFileBytesWithContentType() throws Exception
    {
        when(remote.stat("s1", "app/dist")).thenReturn(stat(true, true, 0));
        when(remote.stat("s1", "app/dist/assets/app.js")).thenReturn(stat(true, false, 4));
        when(remote.download("s1", "app/dist/assets/app.js")).thenReturn("main".getBytes(StandardCharsets.UTF_8));

        AppWorkspaceService.PreviewFile file = service.readPreview(app(), "assets/app.js");

        assertEquals("text/javascript; charset=utf-8", file.contentType());
        assertEquals("main", new String(file.body(), StandardCharsets.UTF_8));
    }

    @Test
    void readPreviewRejectsTraversalBeforeCallingRemote()
    {
        assertThrows(ServiceException.class, () -> service.readPreview(app(), "../../etc/passwd"));
        verify(remote, never()).stat(anyString(), anyString());
    }

    @Test
    void stageBuildDirExtractsRemoteZipForPublish() throws Exception
    {
        when(remote.stat("s1", "app/dist")).thenReturn(stat(true, true, 0));
        when(remote.downloadZip("s1", "app/dist")).thenReturn(zipOf(Map.of("index.html", "<html/>")));

        Path staged = service.stageBuildDir(app());
        try
        {
            assertTrue(Files.isRegularFile(staged.resolve("index.html")));
        }
        finally
        {
            Files.deleteIfExists(staged.resolve("index.html"));
            Files.deleteIfExists(staged);
        }
    }

    private static byte[] zipOf(Map<String, String> files) throws Exception
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8))
        {
            for (Map.Entry<String, String> entry : files.entrySet())
            {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
