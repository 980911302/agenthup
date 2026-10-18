package com.ruoyi.system.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.tool.ToolCallback;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * bash 输出被截断时,交给模型的那个「全文路径」必须是模型真能读到的路径。
 *
 * <p>原先落 {@code Files.createTempFile}:文件确实写出去了,但 {@code read} 经
 * {@code ProjectPaths.resolve} 解析,会话一绑定,工作区外的绝对路径一律
 * 「路径必须位于会话工作区内」—— 等于告诉模型「全文在这」却不给钥匙,
 * 它只能重跑一遍命令。所以这里不测「文件写出来了」,而是端到端测
 * 「把提示里那个路径原样交给 read,能拿回全文」。
 */
class ShellToolTruncationTest
{
    /** 行数超 DEFAULT_MAX_LINES(2000),必定触发尾部截断 */
    private static final String LONG_OUTPUT_CMD = "{\"command\":\"seq 1 5000\"}";

    /** 路径必须紧贴 ']' 结束,中间不许夹标点 —— 否则模型会把标点当成文件名的一部分 */
    private static final Pattern FULL_OUTPUT = Pattern.compile("Full output: ([^\\]\\s]+)]");

    @TempDir
    Path workspaceRoot;

    @Test
    void truncatedBashOutput_fullTextIsReadableByTheReadTool() throws Exception
    {
        AiToolProperties props = props();
        String prev = WorkspaceContext.bind("s-trunc-1");
        try
        {
            String result = new ShellTool(props).bashTool().call(LONG_OUTPUT_CMD);

            assertTrue(result.contains("Truncated"), result);
            assertTrue(result.contains("of 5000 lines"), "提示里要说清共多少行: " + result);
            String path = fullOutputPath(result);
            assertFalse(path.startsWith("/"), "必须给工作区相对路径,绝对路径模型读不到: " + path);
            assertTrue(path.startsWith(ShellTool.ARCHIVE_DIR + "/"),
                    "归档进 truncated/,不要混进给用户看的 outputs/: " + path);

            // 端到端:模型拿到的路径原样交给 read,必须取回被截掉的开头
            String readBack = new FileTools(props).readTool()
                    .call("{\"path\":\"" + path + "\"}");
            assertTrue(readBack.contains("1: 1"), "全文开头(第 1 行)应在归档里: " + brief(readBack));
            assertTrue(result.contains("5000"), "预览段保的是尾部,末行必须在");
        }
        finally
        {
            WorkspaceContext.restore(prev);
        }
    }

    /** 没截断就不该凭空在工作区里建目录 —— 工作区是用户会看的,不能留无谓的空壳。 */
    @Test
    void shortBashOutput_leavesNoArchive() throws Exception
    {
        AiToolProperties props = props();
        String prev = WorkspaceContext.bind("s-trunc-2");
        try
        {
            String result = new ShellTool(props).bashTool().call("{\"command\":\"echo hi\"}");

            assertFalse(result.contains("Truncated"), result);
            assertFalse(Files.exists(workspaceRoot.resolve("s-trunc-2").resolve(ShellTool.ARCHIVE_DIR)),
                    "未截断时不该建归档目录");
        }
        finally
        {
            WorkspaceContext.restore(prev);
        }
    }

    /**
     * 归档文件不算「这条命令改了什么」:每条输出超限的命令都会多一个归档文件,
     * 算进变更清单的话前端的「本次改动」永远挂着一条与用户意图无关的新增。
     */
    @Test
    void archivedFullOutput_isNotReportedAsWorkspaceChange() throws Exception
    {
        AiToolProperties props = props();
        String prev = WorkspaceContext.bind("s-trunc-3");
        try
        {
            ToolCallback bash = new ShellTool(props).bashTool();
            String result = bash.call(LONG_OUTPUT_CMD);
            assertTrue(result.contains("Truncated"), result);

            java.util.List<UiArtifact> artifacts = ((UiArtifactAware) bash).lastArtifacts();
            assertTrue(artifacts == null || artifacts.isEmpty(),
                    "只写了归档文件时不该产生工作区变更: " + artifacts);
            // 文件确实写出去了,只是不进变更清单
            assertTrue(Files.isDirectory(workspaceRoot.resolve("s-trunc-3").resolve(ShellTool.ARCHIVE_DIR)));
        }
        finally
        {
            WorkspaceContext.restore(prev);
        }
    }

    private AiToolProperties props()
    {
        AiToolProperties props = new AiToolProperties();
        props.setWorkspaceRoot(workspaceRoot.toAbsolutePath().toString());
        props.setShellEnabled(true);
        props.setShellTimeoutMs(20_000L);
        return props;
    }

    private static String fullOutputPath(String result)
    {
        Matcher m = FULL_OUTPUT.matcher(result);
        assertTrue(m.find(), "截断提示里必须带全文路径: " + brief(result));
        String path = m.group(1);
        assertNotNull(path);
        return path;
    }

    private static String brief(String s)
    {
        return s.length() <= 400 ? s : s.substring(0, 400) + "…";
    }

    /** 行数统计只用于提示文案,但错了会让模型以为输出没截断。 */
    @Test
    void tailPreview_keepsLastLines()
    {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5000; i++)
        {
            sb.append("line").append(i).append('\n');
        }

        String preview = ShellTool.tailPreview(sb.toString());

        assertTrue(preview.contains("line4999"), "尾部必须在");
        assertFalse(preview.contains("line0\n"), "头部应被丢掉");
        assertTrue(preview.split("\n", -1).length <= ShellTool.DEFAULT_MAX_LINES,
                "保留行数不得超过上限,实际=" + preview.split("\n", -1).length);
    }
}
