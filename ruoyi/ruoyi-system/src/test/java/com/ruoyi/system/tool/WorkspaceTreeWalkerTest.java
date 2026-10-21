package com.ruoyi.system.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.ruoyi.common.exception.ServiceException;

class WorkspaceTreeWalkerTest
{
    @TempDir
    Path tmp;

    @Test
    void uploadSourceMapsToStableWorkspacePartitions()
    {
        assertEquals("uploads", WorkspaceTreeWalker.uploadDirectory(null));
        assertEquals("uploads", WorkspaceTreeWalker.uploadDirectory("user"));
        assertEquals("outputs", WorkspaceTreeWalker.uploadDirectory("ai"));
        assertThrows(ServiceException.class, () -> WorkspaceTreeWalker.uploadDirectory("other"));
    }

    @Test
    void topLevelPartitionsHaveUserFacingLabelsWithoutChangingPaths() throws Exception
    {
        Files.createDirectories(tmp.resolve("uploads"));
        Files.createDirectories(tmp.resolve("outputs"));
        Files.writeString(tmp.resolve("uploads/input.txt"), "in");
        Files.writeString(tmp.resolve("outputs/report.txt"), "out");

        WorkspaceTreeWalker.TreeResult tree = WorkspaceTreeWalker.walk(tmp);

        WorkspaceTreeWalker.Node uploads = tree.nodes.stream()
                .filter(n -> "uploads".equals(n.path)).findFirst().orElseThrow();
        WorkspaceTreeWalker.Node outputs = tree.nodes.stream()
                .filter(n -> "outputs".equals(n.path)).findFirst().orElseThrow();
        assertEquals("个人文件上传", uploads.displayName);
        assertEquals("AI 生成文件", outputs.displayName);
        assertEquals("uploads/input.txt", uploads.children.get(0).path);
        assertEquals("outputs/report.txt", outputs.children.get(0).path);
    }

    @Test
    void optionsSkipNoiseDirsAndRelaxDepthForAppSourceTree() throws Exception
    {
        Files.createDirectories(tmp.resolve("src/pages"));
        Files.createDirectories(tmp.resolve("node_modules/pkg"));
        Files.writeString(tmp.resolve("src/pages/Index.tsx"), "x");
        Files.writeString(tmp.resolve("node_modules/pkg/index.js"), "x");

        // 默认 5 层够不到 src/pages/Index.tsx 之外的东西;这里同时验证 skip 生效
        WorkspaceTreeWalker.TreeResult tree = WorkspaceTreeWalker.walk(tmp,
                new WorkspaceTreeWalker.WalkOptions(8, 800, java.util.Set.of("node_modules")));

        WorkspaceTreeWalker.Node src = tree.nodes.stream()
                .filter(n -> "src".equals(n.path)).findFirst().orElseThrow();
        assertEquals("src/pages/Index.tsx", src.children.get(0).children.get(0).path);
        assertEquals(false, tree.nodes.stream().anyMatch(n -> "node_modules".equals(n.path)));
        assertEquals(false, tree.truncated);
    }
}
