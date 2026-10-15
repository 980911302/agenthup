package com.ruoyi.system.ai.app;

/**
 * 「打开应用」结果:宿主据此渲染 iframe 并向应用注入数据上下文。
 *
 * <p>入口地址里的 ticket 是短时预览票据(10 分钟,可重复使用 —— 一个页面加 N 个资源请求),
 * 浏览器 iframe 无法携带 Authorization 头,票据即凭证;到期后宿主重新调用 open 换新。
 *
 * @param appId      应用ID
 * @param appName    应用名称
 * @param appToken   应用数据令牌(HS256,claims 见 AppDataService.mintToken)
 * @param apiBase    数据面公开地址(如 {@code /app-data})
 * @param profile    schema 名({@code app_{appId}})
 * @param expiresAt  数据令牌过期时间(epoch 秒)
 * @param entryPath  预览入口路径(相对前端 API 前缀,如 {@code /ai/app/preview/{ticket}/index.html})
 */
public record AiAppOpenResult(
        Long appId,
        String appName,
        String appToken,
        String apiBase,
        String profile,
        long expiresAt,
        String entryPath)
{
}
