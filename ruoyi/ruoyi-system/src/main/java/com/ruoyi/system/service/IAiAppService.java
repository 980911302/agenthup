package com.ruoyi.system.service;

import java.util.List;

import com.ruoyi.system.ai.app.AiAppOpenResult;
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

    /**
     * 解析应用并落定「应用名称/描述」(工具 {@code appCreate} 的入口)。
     *
     * <p>为什么要单独一个入口:应用默认名取自会话标题(用户那句原话),当站名很难看。
     * 模型在开工前跟用户对齐一个名称,通过本方法写进去 —— 已存在则改名(改名只动
     * app_name/description,不动绑定与模版快照),不存在则用给定的名字创建。
     *
     * @param preferredName 期望的应用名;为空则退回会话标题
     * @param description   应用描述;为空不改写
     */
    AiApp resolveForSession(String sessionId, Long userId, String username, boolean admin,
            String preferredName, String description);

    /** 按 ID 查未删应用,无则返回 null */
    AiApp selectAiAppById(Long appId);

    /**
     * 按会话解析**已绑定**的应用(只查不建):会话挂项目查项目绑定,否则查会话绑定。
     * 会话不存在或未绑定都返回 null —— 聊天页用它决定是否显示右侧应用预览。
     */
    AiApp selectBoundApp(String sessionId, Long userId);

    /** 我的应用列表(强制归属当前用户;名称模糊查询) */
    List<AiApp> selectMyAppList(Long userId, AiApp query);

    /**
     * 「打开应用」:签发数据令牌与预览票据,返回宿主渲染 iframe 与注入上下文所需的全部信息
     * (令牌/apiBase/profile/入口路径)。仅应用属主可打开。
     *
     * <p>入口路径里的预览票据有效期 10 分钟、可重复使用(页面 + 子资源共用),到期后重新调用本方法换新。
     */
    AiAppOpenResult openApp(Long appId, Long userId);

    /**
     * **会话被删除时**连带删除它绑定的应用。
     *
     * <p>应用是「会话/项目的产物」:会话没了,它就没有归属者了。连同数据空间
     * (PG schema)、应用内助手、各使用者的运行空间与运行项目、已发布站点一起清掉 ——
     * 只删应用行会留下大量孤儿。
     *
     * <p>调用方必须在**事务提交后**调(见 AiChatSessionServiceImpl 的 afterCommit 钩子):
     * drop schema、删目录都是不可回滚的副作用。
     */
    void deleteAppBoundToSession(String sessionId);

    /** 项目被删除时连带删除它绑定的应用(会话绑定的那条由会话删除路径负责)。 */
    void deleteAppBoundToProject(Long projectId);
}
