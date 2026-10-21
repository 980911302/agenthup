package com.ruoyi.system.ai.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.tool.WorkspaceSandbox;

/**
 * 应用源码的**只读**浏览(「更多 → 文件」)。
 *
 * <p>应用源码就在工作区的 {@code app/} 下(智能体写代码的地方),这里把整棵树一次读出来
 * 交给前端渲染,并按需读单个文件。三点克制:
 * <ul>
 *   <li>只读:没有任何写接口 —— 改代码要走智能体,否则「模型以为它写的」和「实际在跑的」
 *       会分叉;</li>
 *   <li>只看源码:跳过 {@code node_modules} / {@code dist} / {@code .git} 这些噪音,
 *       否则树里几万个文件既没用又慢;</li>
 *   <li>单文件上限 200KB、二进制不返回正文(只给大小),避免把大文件塞进浏览器。</li>
 * </ul>
 *
 * <p>所有路径都过 {@link WorkspaceSandbox#resolveSafe} 校验,越界一律拒绝。
 *
 * @author ruoyi
 */
@Service
public class AppFileService
{
    /** 树最多返回多少个节点(超出就截断并标记) */
    public static final int MAX_ENTRIES = 800;

    /** 最多下钻几层 */
    public static final int MAX_DEPTH = 8;

    /** 单文件正文上限 */
    public static final int MAX_TEXT_BYTES = 200 * 1024;

    /** 不展示的目录(依赖与产物,不是源码) */
    private static final Set<String> SKIP_DIRS = Set.of(
            "node_modules", "dist", ".git", ".next", ".turbo", "coverage", ".cache");

    /** 文本文件后缀白名单:不在里面的按二进制处理(只给大小) */
    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            "ts", "tsx", "js", "jsx", "mjs", "cjs", "vue", "css", "scss", "sass", "less",
            "html", "htm", "json", "jsonc", "md", "mdx", "txt", "yml", "yaml", "toml",
            "sh", "bash", "sql", "xml", "svg", "env", "gitignore", "npmrc", "editorconfig",
            "py", "java", "go", "rs", "rb", "php", "c", "h", "cpp", "hpp", "prisma");

    private final AppBuildDirResolver buildDirResolver;

    private final AppWorkspaceService appWorkspaceService;

    public AppFileService(AppBuildDirResolver buildDirResolver, AppWorkspaceService appWorkspaceService)
    {
        this.buildDirResolver = buildDirResolver;
        this.appWorkspaceService = appWorkspaceService;
    }

    /**
     * 应用源码树。
     *
     * @return {@code {root, entries:[{path, name, dir, size}], truncated}}
     */
    public Map<String, Object> tree(AiApp app)
    {
        if (appWorkspaceService != null && appWorkspaceService.remoteEnabled())
        {
            AppWorkspaceService.SourceTree remote = appWorkspaceService.tree(app);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("root", "app");
            data.put("entries", remote.entries());
            data.put("truncated", remote.truncated());
            return data;
        }
        Path appDir = buildDirResolver.resolveAppDir(app);
        if (!Files.isDirectory(appDir))
        {
            throw new ServiceException("应用还没有源码目录:让搭建智能体先在工作区生成 app/ 再试");
        }
        List<Map<String, Object>> entries = new ArrayList<>();
        boolean[] truncated = { false };
        try
        {
            Files.walkFileTree(appDir, Set.of(), MAX_DEPTH, new SimpleFileVisitor<>()
            {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
                {
                    if (dir.equals(appDir))
                    {
                        return FileVisitResult.CONTINUE;
                    }
                    String name = dir.getFileName().toString();
                    if (SKIP_DIRS.contains(name))
                    {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    if (entries.size() >= MAX_ENTRIES)
                    {
                        truncated[0] = true;
                        return FileVisitResult.TERMINATE;
                    }
                    entries.add(entry(appDir, dir, true));
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                {
                    if (entries.size() >= MAX_ENTRIES)
                    {
                        truncated[0] = true;
                        return FileVisitResult.TERMINATE;
                    }
                    if (attrs.isRegularFile() && !SKIP_DIRS.contains(file.getFileName().toString()))
                    {
                        entries.add(entry(appDir, file, false));
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        catch (IOException e)
        {
            throw new ServiceException("应用源码读取失败: " + e.getMessage());
        }
        // 目录在前、同级按名字排:前端直接渲染成树,不用自己排序
        entries.sort(Comparator
                .comparing((Map<String, Object> item) -> String.valueOf(item.get("path")))
                .thenComparing(item -> Boolean.TRUE.equals(item.get("dir")) ? 0 : 1));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("root", "app");
        data.put("entries", entries);
        data.put("truncated", truncated[0]);
        return data;
    }

    /**
     * 读单个文件。
     *
     * @param relative 相对 {@code app/} 的路径(如 {@code src/pages/Index.tsx})
     * @return {@code {path, size, binary, truncated, text}}
     */
    public Map<String, Object> read(AiApp app, String relative)
    {
        if (appWorkspaceService != null && appWorkspaceService.remoteEnabled())
        {
            return readRemote(app, relative);
        }
        Path appDir = buildDirResolver.resolveAppDir(app);
        Path target;
        try
        {
            target = WorkspaceSandbox.resolveSafe(appDir, relative);
        }
        catch (IOException | SecurityException e)
        {
            throw new ServiceException("文件路径非法");
        }
        if (!Files.isRegularFile(target))
        {
            throw new ServiceException("文件不存在: " + relative);
        }
        long size;
        try
        {
            size = Files.size(target);
        }
        catch (IOException e)
        {
            throw new ServiceException("文件读取失败: " + e.getMessage());
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("path", relative);
        data.put("size", size);
        boolean text = isText(relative);
        data.put("binary", !text);
        if (!text)
        {
            data.put("truncated", false);
            data.put("text", "");
            return data;
        }
        boolean truncated = size > MAX_TEXT_BYTES;
        data.put("truncated", truncated);
        try
        {
            byte[] bytes = Files.readAllBytes(target);
            int limit = (int) Math.min(bytes.length, MAX_TEXT_BYTES);
            String content = new String(bytes, 0, limit, StandardCharsets.UTF_8);
            // 读到半个多字节字符时末尾会有 �,截断时去掉
            if (truncated && !content.isEmpty() && content.charAt(content.length() - 1) == '\uFFFD')
            {
                content = content.substring(0, content.length() - 1);
            }
            data.put("text", content);
        }
        catch (IOException e)
        {
            throw new ServiceException("文件读取失败: " + e.getMessage());
        }
        return data;
    }

    /** 远端分支:文本判定与截断规则和本地一致,正文经 /ws/download 取回。 */
    private Map<String, Object> readRemote(AiApp app, String relative)
    {
        boolean text = isText(relative);
        AppWorkspaceService.SourceFile file =
                appWorkspaceService.readSource(app, relative, text, MAX_TEXT_BYTES);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("path", relative);
        data.put("size", file.size());
        data.put("binary", file.binary());
        data.put("truncated", file.truncated());
        data.put("text", file.text());
        return data;
    }

    private Map<String, Object> entry(Path root, Path path, boolean dir)
    {
        Map<String, Object> item = new LinkedHashMap<>();
        String relative = root.relativize(path).toString().replace('\\', '/');
        item.put("path", relative);
        item.put("name", path.getFileName().toString());
        item.put("dir", dir);
        item.put("size", dir ? 0L : sizeOf(path));
        return item;
    }

    private long sizeOf(Path path)
    {
        try
        {
            return Files.size(path);
        }
        catch (IOException e)
        {
            return 0L;
        }
    }

    private boolean isText(String relative)
    {
        String name = relative.contains("/") ? relative.substring(relative.lastIndexOf('/') + 1) : relative;
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.startsWith(".") && !lower.contains("."))
        {
            // .gitignore / .env 这类点文件按文本处理
            return true;
        }
        int dot = lower.lastIndexOf('.');
        if (dot < 0)
        {
            return true;
        }
        return TEXT_EXTENSIONS.contains(lower.substring(dot + 1));
    }
}
