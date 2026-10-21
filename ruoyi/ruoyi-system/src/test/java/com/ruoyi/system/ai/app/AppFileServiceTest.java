package com.ruoyi.system.ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.ruoyi.system.domain.AiApp;

/** 应用源码浏览的远端分支:形状必须与本地一致(entries/path/dir/size、text/binary/truncated)。 */
class AppFileServiceTest
{
    @Test
    void treeAndReadUseRemoteGatewayWhenEnabled()
    {
        AppBuildDirResolver resolver = mock(AppBuildDirResolver.class);
        AppWorkspaceService gateway = mock(AppWorkspaceService.class);
        when(gateway.remoteEnabled()).thenReturn(true);
        when(gateway.tree(any())).thenReturn(new AppWorkspaceService.SourceTree(List.of(
                Map.of("path", "src/App.tsx", "name", "App.tsx", "dir", false, "size", 120L)), false));
        when(gateway.readSource(any(), eq("src/App.tsx"), eq(true), anyLong()))
                .thenReturn(new AppWorkspaceService.SourceFile(120L, false, false, "export default App"));

        AppFileService service = new AppFileService(resolver, gateway);
        AiApp app = new AiApp();
        app.setAppId(1L);

        Map<String, Object> tree = service.tree(app);
        assertEquals("app", tree.get("root"));
        assertEquals(1, ((List<?>) tree.get("entries")).size());
        assertEquals(false, tree.get("truncated"));

        Map<String, Object> read = service.read(app, "src/App.tsx");
        assertEquals("src/App.tsx", read.get("path"));
        assertEquals(120L, read.get("size"));
        assertEquals(false, read.get("binary"));
        assertEquals(false, read.get("truncated"));
        assertEquals("export default App", read.get("text"));
    }
}
