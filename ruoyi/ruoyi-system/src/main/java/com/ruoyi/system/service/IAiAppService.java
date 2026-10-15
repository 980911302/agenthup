package com.ruoyi.system.service;

import com.ruoyi.system.ai.app.AiAppDataContext;
import com.ruoyi.system.domain.AiApp;

/**
 * 应用 服务层
 *
 * <p>应用的创建与绑定入口:工具(如 appDataCreateTable)在调用前先经
 * {@link #resolveForSession} 拿到当前会话对应的应用;未绑定时按「默认模版」在这里
 * 完成创建(脚手架解包进工作区、供给数据空间、写运行期配置)并绑定。
 *
 * @author ruoyi
 */
public interface IAiAppService
{
    /**
     * 按会话解析应用(创建唯一入口)。
     *
     * <p>规则:会话挂在项目下查项目绑定,否则查会话绑定;命中直接返回。
     * 未命中则用默认模版创建并绑定:会话挂项目时绑项目(项目内会话共享),否则绑会话。
     *
     * <p><b>应用ID 一律由服务端推导,绝不接受模型传入</b> —— 与 AiJobTools 的 owner/agentId 同一条红线。
     *
     * @param admin 管理员放行标记(与 {@code SessionAccessGuard} 同口径;应用属个人数据,通常仍按属主校验)
     */
    AiApp resolveForSession(String sessionId, Long userId, String username, boolean admin);

    /** 按 ID 查未删应用,无则返回 null */
    AiApp selectAiAppById(Long appId);

    /**
     * 为应用签发数据访问上下文(令牌 + apiBase + profile),由宿主(平台前端)转发给应用。
     *
     * <p>仅应用属主可签发;令牌有效期短,过期由宿主重新获取。应用侧据此直连数据面
     * (PostgREST),契约与 SDK 见 docs/应用模块.md。
     */
    AiAppDataContext issueDataContext(Long appId, Long userId);
}
