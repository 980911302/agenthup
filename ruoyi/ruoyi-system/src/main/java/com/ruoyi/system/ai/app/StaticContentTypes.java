package com.ruoyi.system.ai.app;

import java.util.Locale;
import java.util.Map;

/**
 * 静态文件内容类型映射。
 *
 * <p>应用预览({@code AiAppPreviewService})与发布站点({@code AiAppPublishServiceImpl})
 * 共用一份表:同一个 {@code app/dist} 在两个入口下必须以同样的 Content-Type 送出,
 * 否则会出现「预览正常、发布出来白屏」(module 脚本 MIME 不对)这种最难查的差异。
 *
 * @author ruoyi
 */
public final class StaticContentTypes
{
    private static final Map<String, String> CONTENT_TYPES = Map.ofEntries(
            Map.entry("html", "text/html; charset=utf-8"),
            Map.entry("htm", "text/html; charset=utf-8"),
            Map.entry("js", "text/javascript; charset=utf-8"),
            Map.entry("mjs", "text/javascript; charset=utf-8"),
            Map.entry("css", "text/css; charset=utf-8"),
            Map.entry("json", "application/json; charset=utf-8"),
            Map.entry("map", "application/json; charset=utf-8"),
            Map.entry("svg", "image/svg+xml"),
            Map.entry("png", "image/png"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("gif", "image/gif"),
            Map.entry("webp", "image/webp"),
            Map.entry("avif", "image/avif"),
            Map.entry("ico", "image/x-icon"),
            Map.entry("woff", "font/woff"),
            Map.entry("woff2", "font/woff2"),
            Map.entry("ttf", "font/ttf"),
            Map.entry("otf", "font/otf"),
            Map.entry("txt", "text/plain; charset=utf-8"),
            Map.entry("xml", "application/xml; charset=utf-8"),
            Map.entry("wasm", "application/wasm"),
            Map.entry("pdf", "application/pdf"));

    private StaticContentTypes()
    {
    }

    /** 按扩展名给内容类型;未知类型一律 octet-stream(浏览器下载而不是猜着执行) */
    public static String of(String fileName)
    {
        String name = fileName == null ? "" : fileName;
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        return CONTENT_TYPES.getOrDefault(ext, "application/octet-stream");
    }

    /**
     * 路径是否带扩展名。
     *
     * <p>发布站点用它区分「前端路由深链」与「缺失资源」:无扩展名的未命中回落到
     * {@code index.html}(SPA 深链刷新),有扩展名的未命中就老实 404 ——
     * 否则一个写错的 {@code .js} 会拿到 HTML,报错变成诡异的语法错误。
     */
    public static boolean hasExtension(String path)
    {
        if (path == null)
        {
            return false;
        }
        String name = path;
        int slash = name.lastIndexOf('/');
        if (slash >= 0)
        {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        return dot > 0 && dot < name.length() - 1;
    }
}
