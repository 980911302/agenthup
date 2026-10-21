package com.ruoyi.system.ai.app;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.StringUtils;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.tool.RemoteWorkspaceService;
import com.ruoyi.system.tool.WorkspaceScopeService;

/**
 * 应用工作区的远端适配。
 *
 * <p>应用源码/构建产物都在会话(或项目)工作区的 {@code app/} 下。执行型工具切到远端
 * {@code tool-mcp-server}({@code exec-tools-mode=mcp})后,这些文件落在云电脑节点,
 * 主应用的本地磁盘上没有 —— 创建应用解模板、源码浏览、预览、发布、重新构建都必须
 * 走远端,否则表现就是「模板看不见、预览空白、发布失败」。
 *
 * <p>本类只承载**远端分支**,本地分支仍由各调用方原有的 {@code WorkspaceSandbox}
 * 代码处理:这样只改远端链路,不把已经在本地环境验证过的路径一起改掉。
 *
 * @author ruoyi
 */
@Service
public class AppWorkspaceService
{
    private static final Logger log = LoggerFactory.getLogger(AppWorkspaceService.class);

    /** 应用源码/产物在工作区内的目录 */
    public static final String APP_DIR = "app";

    /** 构建产物目录(相对工作区) */
    public static final String DIST_DIR = APP_DIR + "/dist";

    /** 运行期配置文件(平台写入,应用只读) */
    public static final String APP_CONFIG_FILE = "agenthub.app.json";

    /** 应用源码树的遍历预算(比工作区抽屉深,要能展示 src/pages/... ) */
    private static final int APP_TREE_DEPTH = 8;
    private static final int APP_TREE_NODES = 800;

    /** 源码树里不展示的目录:依赖、产物与工具缓存 */
    private static final String APP_TREE_SKIP = "node_modules,dist,.git,.next,.turbo,coverage,.cache";

    /** 单个远端写文件上限(运行期配置/版本号都是小文件) */
    private static final long MAX_WRITE_BYTES = 5L * 1024 * 1024;

    /** 解包构建产物时的条目/字节预算,与 /ws/download-zip 的上限对齐 */
    private static final int MAX_ZIP_ENTRIES = 20000;
    private static final long MAX_ZIP_BYTES = 200L * 1024 * 1024;

    private final WorkspaceScopeService workspaceScopeService;

    private final RemoteWorkspaceService remoteWorkspaceService;

    @Autowired
    public AppWorkspaceService(WorkspaceScopeService workspaceScopeService,
                               RemoteWorkspaceService remoteWorkspaceService)
    {
        this.workspaceScopeService = workspaceScopeService;
        this.remoteWorkspaceService = remoteWorkspaceService;
    }

    /** 远端工作区是否启用;未启用时调用方继续走本地文件系统。 */
    public boolean remoteEnabled()
    {
        return remoteWorkspaceService != null && remoteWorkspaceService.enabled();
    }

    /** 应用的 workspaceKey:挂项目用 project-{id},否则按会话解析(可能因会话已入项目而变成 project-{id})。 */
    public String workspaceKey(AiApp app)
    {
        if (app == null)
        {
            throw new ServiceException("应用不存在");
        }
        if (app.getProjectId() != null)
        {
            return WorkspaceScopeService.projectWorkspaceKey(app.getProjectId());
        }
        String key = workspaceScopeService.resolveWorkspaceKey(app.getSessionId());
        if (StringUtils.isEmpty(key))
        {
            throw new ServiceException("应用未绑定会话或项目,无法定位工作区");
        }
        return key;
    }

    /**
     * 安装脚手架:已存在 {@code app/index.html} 时跳过解包(与本地语义一致),
     * 运行期配置每次覆盖写。
     *
     * @return 是否真的解包了模板
     */
    public boolean installTemplate(AiApp app, byte[] packageBytes, byte[] configBytes)
    {
        String key = workspaceKey(app);
        boolean installed = fileExists(key, APP_DIR + "/index.html");
        if (!installed)
        {
            remoteWorkspaceService.importZip(key, APP_DIR, packageBytes, true);
        }
        else
        {
            log.info("远端工作区已存在应用文件,跳过解包仅补写配置: appId={} key={}", app.getAppId(), key);
        }
        remoteWorkspaceService.write(key, APP_DIR + "/" + APP_CONFIG_FILE, configBytes);
        return !installed;
    }

    public boolean appDirectoryExists(AiApp app)
    {
        Map<String, Object> stat = remoteWorkspaceService.stat(workspaceKey(app), APP_DIR);
        return Boolean.TRUE.equals(stat.get("exists")) && Boolean.TRUE.equals(stat.get("dir"));
    }

    public boolean fileExists(AiApp app, String relative)
    {
        return fileExists(workspaceKey(app), APP_DIR + "/" + relative);
    }

    private boolean fileExists(String key, String path)
    {
        Map<String, Object> stat = remoteWorkspaceService.stat(key, path);
        return Boolean.TRUE.equals(stat.get("exists")) && !Boolean.TRUE.equals(stat.get("dir"));
    }

    /** 应用源码树;路径相对 {@code app/},已跳过 node_modules/dist 等噪音目录。 */
    public SourceTree tree(AiApp app)
    {
        String key = workspaceKey(app);
        Map<String, Object> appStat = remoteWorkspaceService.stat(key, APP_DIR);
        if (!Boolean.TRUE.equals(appStat.get("exists")) || !Boolean.TRUE.equals(appStat.get("dir")))
        {
            throw new ServiceException("应用还没有源码目录:让搭建智能体先在工作区生成 app/ 再试");
        }
        Map<String, Object> result = remoteWorkspaceService.tree(key, APP_DIR,
                APP_TREE_DEPTH, APP_TREE_NODES, APP_TREE_SKIP);
        List<Map<String, Object>> entries = new ArrayList<>();
        flatten(result.get("nodes"), entries);
        entries.sort(Comparator
                .comparing((Map<String, Object> item) -> String.valueOf(item.get("path")))
                .thenComparing(item -> Boolean.TRUE.equals(item.get("dir")) ? 0 : 1));
        return new SourceTree(entries, Boolean.TRUE.equals(result.get("truncated")));
    }

    @SuppressWarnings("unchecked")
    private static void flatten(Object nodes, List<Map<String, Object>> out)
    {
        if (!(nodes instanceof List<?> list))
        {
            return;
        }
        for (Object raw : list)
        {
            if (!(raw instanceof Map<?, ?> node))
            {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("path", node.get("path"));
            item.put("name", node.get("name"));
            item.put("dir", "dir".equals(node.get("type")));
            item.put("size", node.get("size") == null ? 0L : ((Number) node.get("size")).longValue());
            out.add(item);
            flatten(node.get("children"), out);
        }
    }

    /**
     * 读源码文件。文本按扩展名决定是否取正文;非文本或超限只回大小,避免为了预览
     * 把几十 MB 的二进制拉过网络。
     *
     * @param text     调用方的文本判定(与本地分支同一份白名单)
     * @param maxBytes 正文上限
     */
    public SourceFile readSource(AiApp app, String relative, boolean text, long maxBytes)
    {
        String key = workspaceKey(app);
        String full = APP_DIR + "/" + relative;
        Map<String, Object> stat = remoteWorkspaceService.stat(key, full);
        if (!Boolean.TRUE.equals(stat.get("exists")) || Boolean.TRUE.equals(stat.get("dir")))
        {
            throw new ServiceException("文件不存在: " + relative);
        }
        long size = ((Number) stat.getOrDefault("size", 0L)).longValue();
        if (!text)
        {
            return new SourceFile(size, true, false, "");
        }
        // 超大文本不整份拉回内存;正常源码文件都在几十 KB 量级
        if (size > 5L * 1024 * 1024)
        {
            return new SourceFile(size, false, true, "");
        }
        boolean truncated = size > maxBytes;
        byte[] bytes = remoteWorkspaceService.download(key, full);
        int limit = (int) Math.min(bytes.length, maxBytes);
        String content = new String(bytes, 0, limit, StandardCharsets.UTF_8);
        // 截断在多字节字符中间时末尾会出现 �,去掉
        if (truncated && !content.isEmpty() && content.charAt(content.length() - 1) == '\uFFFD')
        {
            content = content.substring(0, content.length() - 1);
        }
        return new SourceFile(size, false, truncated, content);
    }

    /**
     * 预览 {@code app/dist} 下的文件。返回内容类型与完整字节,由控制器决定是否注入桥。
     *
     * <p>目录路径回落到 {@code index.html};缺产物与缺文件都给出与本地分支一致的错误。
     */
    public PreviewFile readPreview(AiApp app, String relativePath)
    {
        // 先做本地路径校验:非法路径不该先发一次远端请求才被拒
        String relative = normalizePreviewPath(relativePath);
        String key = workspaceKey(app);
        Map<String, Object> distStat = remoteWorkspaceService.stat(key, DIST_DIR);
        if (!Boolean.TRUE.equals(distStat.get("exists")) || !Boolean.TRUE.equals(distStat.get("dir")))
        {
            throw new ServiceException(
                    "应用还没有构建产物:让搭建智能体在工作区执行 sh check.sh build 生成 app/dist 后再试");
        }

        String full = DIST_DIR + "/" + relative;
        Map<String, Object> stat = remoteWorkspaceService.stat(key, full);
        if (Boolean.TRUE.equals(stat.get("dir")))
        {
            relative = relative.isEmpty() ? "index.html" : relative.replaceAll("/+$", "") + "/index.html";
            full = DIST_DIR + "/" + relative;
            stat = remoteWorkspaceService.stat(key, full);
        }
        if (!Boolean.TRUE.equals(stat.get("exists")))
        {
            throw new ServiceException("预览文件不存在: " + relativePath);
        }
        byte[] body = remoteWorkspaceService.download(key, full);
        return new PreviewFile(StaticContentTypes.of(relative), body);
    }

    /** 把远端 {@code app/dist} 拉成临时目录;调用方负责在 finally 里删除。 */
    public Path stageBuildDir(AiApp app)
    {
        String key = workspaceKey(app);
        Map<String, Object> stat = remoteWorkspaceService.stat(key, DIST_DIR);
        if (!Boolean.TRUE.equals(stat.get("exists")) || !Boolean.TRUE.equals(stat.get("dir")))
        {
            throw new ServiceException(
                    "应用还没有构建产物:让搭建智能体在工作区执行 sh check.sh build 生成 app/dist 后再试");
        }
        byte[] zip = remoteWorkspaceService.downloadZip(key, DIST_DIR);
        try
        {
            Path temp = Files.createTempDirectory("app-dist-");
            extractZip(zip, temp);
            return temp;
        }
        catch (IOException e)
        {
            throw new ServiceException("拉取构建产物失败: " + e.getMessage());
        }
    }

    /** 读 {@code app/version.json} 原文;读不到返回 null(版本是锦上添花,不该阻断发布)。 */
    public String readVersionFile(AiApp app)
    {
        try
        {
            Map<String, Object> file = remoteWorkspaceService.file(workspaceKey(app), APP_DIR + "/version.json");
            Object content = file.get("content");
            if (content == null || Boolean.TRUE.equals(file.get("binary"))
                    || Boolean.TRUE.equals(file.get("tooLarge")))
            {
                return null;
            }
            return content.toString();
        }
        catch (RuntimeException e)
        {
            log.debug("读取远端应用版本失败(忽略): appId={} cause={}", app.getAppId(), e.getMessage());
            return null;
        }
    }

    /** 写工作区内的文本文件(远端);当前用于版本号等小文件。 */
    public void writeText(AiApp app, String relativeToApp, String content)
    {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_WRITE_BYTES)
        {
            throw new ServiceException("文件超过 " + (MAX_WRITE_BYTES / 1024) + "KB 上限");
        }
        remoteWorkspaceService.write(workspaceKey(app), APP_DIR + "/" + relativeToApp, bytes);
    }

    /** 预览路径归一化:去掉前导斜杠,拒绝 .. 段;空路径视作 index.html。 */
    static String normalizePreviewPath(String relativePath)
    {
        String path = relativePath == null ? "" : relativePath.trim().replace('\\', '/');
        while (path.startsWith("/"))
        {
            path = path.substring(1);
        }
        if (path.isEmpty())
        {
            return "index.html";
        }
        for (String segment : path.split("/"))
        {
            if ("..".equals(segment))
            {
                throw new ServiceException("非法的预览路径");
            }
        }
        return path;
    }

    private static void extractZip(byte[] zipBytes, Path targetDir) throws IOException
    {
        int entries = 0;
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8))
        {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null)
            {
                String name = entry.getName() == null ? "" : entry.getName().replace('\\', '/');
                if (name.isBlank() || name.startsWith("__MACOSX/") || name.endsWith(".DS_Store"))
                {
                    continue;
                }
                if (++entries > MAX_ZIP_ENTRIES)
                {
                    throw new ServiceException("构建产物文件数超过 " + MAX_ZIP_ENTRIES + " 个");
                }
                Path target = targetDir.resolve(name).normalize();
                if (!target.startsWith(targetDir))
                {
                    throw new ServiceException("构建产物包含非法路径: " + name);
                }
                if (name.endsWith("/"))
                {
                    Files.createDirectories(target);
                    continue;
                }
                Files.createDirectories(target.getParent());
                long written = copyLimited(zip, target, MAX_ZIP_BYTES - total);
                total += written;
                if (total > MAX_ZIP_BYTES)
                {
                    throw new ServiceException("构建产物超过 " + (MAX_ZIP_BYTES / 1024 / 1024) + "MB");
                }
            }
        }
    }

    private static long copyLimited(InputStream in, Path target, long limit) throws IOException
    {
        if (limit <= 0)
        {
            throw new ServiceException("构建产物超过 " + (MAX_ZIP_BYTES / 1024 / 1024) + "MB");
        }
        long written = 0;
        byte[] chunk = new byte[8192];
        try (java.io.OutputStream out = Files.newOutputStream(target))
        {
            int read;
            while ((read = in.read(chunk)) >= 0)
            {
                written += read;
                if (written > limit)
                {
                    throw new ServiceException("构建产物超过 " + (MAX_ZIP_BYTES / 1024 / 1024) + "MB");
                }
                out.write(chunk, 0, read);
            }
        }
        return written;
    }

    /** 预览文件:内容类型 + 完整字节 */
    public record PreviewFile(String contentType, byte[] body)
    {
    }

    /** 源码文件视图 */
    public record SourceFile(long size, boolean binary, boolean truncated, String text)
    {
    }

    /** 源码树结果 */
    public record SourceTree(List<Map<String, Object>> entries, boolean truncated)
    {
    }
}
