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
 * @param owner      调用者是否应用归属人。非归属人也能打开(同平台已登录即可),
 *                   但搭建侧动作(发布/撤销)只在归属人界面出现 —— 服务端另有归属校验
 * @param assistant  应用内助手上下文;null = 该应用没有助手或助手已停用,宿主不挂浮窗
 */
public record AiAppOpenResult(
        Long appId,
        String appName,
        String appToken,
        String apiBase,
        String profile,
        long expiresAt,
        String entryPath,
        boolean owner,
        Assistant assistant)
{
    /**
     * 应用内助手。
     *
     * <p>{@code projectId} 是**该使用者**在这个应用下的运行项目:会话、历史、工作区
     * 都挂它,所以不同使用者互不可见。{@code sessionType} 区分预览({@code app_runtime_preview})
     * 与正式({@code app_runtime}),两者的历史不混在一起。
     *
     * @param agentId     助手智能体ID
     * @param agentName   助手名
     * @param description 助手描述
     * @param icon        助手图标
     * @param projectId   运行项目ID
     * @param sessionType 运行会话类型
     */
    public record Assistant(
            Long agentId,
            String agentName,
            String description,
            String icon,
            Long projectId,
            String sessionType)
    {
    }
}
