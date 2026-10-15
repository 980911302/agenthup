package com.ruoyi.system.ai.app;

/**
 * 应用侧数据访问上下文:宿主拿到后转发给应用,应用据此直连数据面(PostgREST)。
 *
 * <p>令牌是 HS256 JWT,claims 见 {@code AppDataService.mintToken}:{@code role=app_{appId}_owner}、
 * {@code app}/{@code sub}。有效期短(默认 2 小时),过期由宿主重新获取。
 *
 * @param appId      应用ID
 * @param appName    应用名称(宿主展示用)
 * @param token      应用令牌(Bearer)
 * @param apiBase    数据面公开地址(如 {@code /app-data})
 * @param profile    schema 名({@code app_{appId}}),应用读写请求头 Content-Profile/Accept-Profile 的值
 * @param expiresAt  令牌过期时间(epoch 秒)
 */
public record AiAppDataContext(
        Long appId,
        String appName,
        String token,
        String apiBase,
        String profile,
        long expiresAt)
{
}
