package com.ruoyi.system.ai.app;

import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.StringUtils;
import com.ruoyi.system.ai.agent.AiAgentTypes;
import com.ruoyi.system.domain.AiAgent;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.domain.AiAppRuntime;
import com.ruoyi.system.domain.AiChatSessionAgent;
import com.ruoyi.system.domain.AiProject;
import com.ruoyi.system.domain.AiTool;
import com.ruoyi.system.mapper.AiAppMapper;
import com.ruoyi.system.mapper.AiAppRuntimeMapper;
import com.ruoyi.system.mapper.AiChatSessionMapper;
import com.ruoyi.system.mapper.AiProjectMapper;
import com.ruoyi.system.mapper.AiToolMapper;
import com.ruoyi.system.service.IAiAgentService;

/**
 * 应用内助手:创建、运行空间与清理。
 *
 * <p><b>一个应用一个助手</b>({@code ai_app.runtime_agent_id},agent_type=app_runtime),
 * 新建应用时同事务创建;<b>每个使用者一个运行项目</b>
 * ({@code ai_app_runtime},project_type=application_runtime),打开应用时按需补建。
 *
 * <p>助手面向的是**应用的使用者**而不是开发者:它不知道代码、页面结构这些事,
 * 只在运行工作区里帮使用者处理文件与业务。所以提示词里刻意不提任何技术词。
 *
 * <p>存量应用不回填:只有本类上线之后新建的应用才有助手。
 */
@Service
public class AiAppAssistantService
{
    private static final Logger log = LoggerFactory.getLogger(AiAppAssistantService.class);

    /** 运行项目的用途标记(ai_project.project_type);带这个标记的项目不进用户的「项目」列表。 */
    public static final String PROJECT_TYPE_RUNTIME = "application_runtime";

    /** 正式运行会话的 session_type。 */
    public static final String SESSION_TYPE_RUNTIME = "app_runtime";

    /** 预览态运行会话的 session_type;与正式态分开,便于排查与统计。 */
    public static final String SESSION_TYPE_RUNTIME_PREVIEW = "app_runtime_preview";

    /**
     * 助手默认绑定的工具(按 tool_code 解析成 tool_id,B 端工具表里没有的跳过)。
     *
     * <ul>
     *   <li>文件与命令:read / write / edit / grep / find / ls / bash —— 在运行工作区里干活;</li>
     *   <li>{@code batch_search}:anysearch MCP 的联网搜索,查外部公开资料。
     *       MCP 没装或被停用时会静默跳过,不影响建助手。</li>
     * </ul>
     *
     * <p>页面读取/操作/截图(readCurrentApp / operateCurrentApp / captureCurrentApp)
     * 属于渠道工具,由前端宿主随会话声明,不在 ai_tool 表里。
     */
    private static final List<String> DEFAULT_TOOL_CODES = List.of(
            "read", "write", "edit", "grep", "find", "ls", "bash", "batch_search");

    /**
     * 助手提示词里固定的行为规则。
     *
     * <p>原则与 baize 一致:关卡写在提示词里(必须每轮生效),规范交给模板与工具描述。
     */
    private static final String RUNTIME_RULES = "# 你能做什么\n"
            + "- 页面:用 readCurrentApp 看当前页面有什么(元素的编号 ref、名称、当前值、是否写入类),"
            + "用 operateCurrentApp 按编号点击/填写/选择/勾选/按键/滚动。\n"
            + "- 业务:先 getAppMethods 看这个应用声明了哪些业务方法(参数结构也在里面),再 callAppMethod 调用。"
            + "**应用内的业务数据优先走方法,不要猜,也不要试图直接连数据库。**\n"
            + "- 文件:同一使用者在这个应用里的会话共享运行工作区,可以用 read、write、edit、grep、find、ls、bash"
            + " 处理文件、生成文档。只报告实际生成成功的文件,不臆造路径。\n"
            + "- 外部资料:用 batch_search 查公开信息。\n\n"
            + "# 纪律\n"
            + "- 操作页面前先 readCurrentApp;编号以最近一次读取为准,页面变化后重新读。\n"
            + "- 会改数据的动作(保存/提交/删除/确定/审核,或方法描述里写了会写入)必须先向使用者说明"
            + "要改什么、等对方同意再执行;页面工具在该步传 confirmed: true。\n"
            + "- 使用者只让你「填好」时,填完就停下,请他检查后自己提交。\n"
            + "- 需要看版面或报错时才截图;截图失败不要反复重试,改用 readCurrentApp 读信息。\n"
            + "- 应用内业务数据以 callAppMethod 的实际返回为准,不要用搜索或记忆替代。\n\n"
            + "# 做不到时\n"
            + "- 用业务语言一句话说明做不到,不要提方法、接口、工具名这类技术词。\n"
            + "- 紧接着给出最接近的替代做法:能做的部分直接帮他做,或者把内容整理好方便他复制。\n\n"
            + "# 回复\n"
            + "- 简洁,先给结论;用使用者的语言回复。";

    @Autowired
    private IAiAgentService aiAgentService;

    @Autowired
    private AiAppMapper aiAppMapper;

    @Autowired
    private AiAppRuntimeMapper aiAppRuntimeMapper;

    @Autowired
    private AiProjectMapper aiProjectMapper;

    @Autowired
    private AiToolMapper aiToolMapper;

    @Autowired
    private AiChatSessionMapper aiChatSessionMapper;

    /** 助手提示词:应用名与简介在前,行为规则在后。没有简介时不写空句子。 */
    static String runtimePrompt(String appName, String appDescription)
    {
        String intro = "你是「" + appName + "」的应用助手,帮使用者在这个应用里查数据、办业务、整理资料。";
        if (StringUtils.isNotEmpty(appDescription))
        {
            intro += "应用简介:" + appDescription.trim();
        }
        return intro + "\n\n" + RUNTIME_RULES;
    }

    /**
     * 为新建的应用创建助手并写回 {@code ai_app.runtime_agent_id}。
     *
     * <p>只从「创建该应用的会话所绑定的主智能体」**继承模型绑定**,
     * 不复制它的工具、提示词、技能与子智能体 —— 那些属于搭建期,与运行期的助手无关。
     *
     * @return 新建的助手;拿不到模型绑定时返回 null(应用仍然可用,只是没有助手)
     */
    @Transactional(rollbackFor = Exception.class)
    public AiAgent ensureAgent(AiApp app, String sessionId, Long ownerUserId, String username)
    {
        if (app == null || app.getAppId() == null)
        {
            return null;
        }
        List<Long> toolIds = resolveDefaultToolIds();
        AiAgent agent = new AiAgent();
        agent.setAgentName(agentName(app.getAppName()));
        agent.setAgentDesc(app.getDescription());
        agent.setAgentRole(runtimePrompt(app.getAppName(), app.getDescription()));
        agent.setAgentType(AiAgentTypes.APP_RUNTIME);
        // 内部用途:既不能公开(否则会出现在所有人的选单里),也不接受被别人挂成子智能体
        agent.setIsPublic("0");
        agent.setStatus("0");
        agent.setCreateBy(username);
        agent.setToolIds(toolIds.isEmpty() ? null : toolIds.toArray(new Long[0]));
        inheritModelCode(agent, sessionId);
        if (StringUtils.isEmpty(agent.getModelCode()))
        {
            // 不阻断建应用(助手是增强能力),但没有模型的助手会在 prepare 里被跳过,
            // 所以这里必须留下可排查的痕迹:否则现象是「建了应用但一直没有助手」。
            log.warn("应用助手创建时没有继承到模型,打开应用时将不挂浮窗 "
                    + "(去智能体管理页给该助手补 model_code): appId={} sessionId={}",
                    app.getAppId(), sessionId);
        }
        aiAgentService.insertAiAgent(agent);
        app.setRuntimeAgentId(agent.getAgentId());
        AiApp update = new AiApp();
        update.setAppId(app.getAppId());
        update.setRuntimeAgentId(agent.getAgentId());
        update.setUpdateBy(username);
        aiAppMapper.updateAiApp(update);
        // 写完必须回读校验:updateAiApp 的 SET 是逐列 <if> 拼的,漏一列不会报错,
        // 只会静默不写 —— 现象是「助手建出来了、应用却不认它、界面永远没有助手」。
        // 真实踩过一次(runtime_agent_id 漏在 update 里),所以这里留一道响亮的护栏。
        AiApp persisted = aiAppMapper.selectAiAppById(app.getAppId());
        if (persisted == null || !agent.getAgentId().equals(persisted.getRuntimeAgentId()))
        {
            log.error("应用助手写回失败:ai_app.runtime_agent_id 没更新(检查 updateAiApp 的 SET 是否漏列)"
                    + " appId={} agentId={} actual={}", app.getAppId(), agent.getAgentId(),
                    persisted == null ? null : persisted.getRuntimeAgentId());
        }
        else
        {
            log.info("应用助手已创建: appId={} agentId={} tools={}",
                    app.getAppId(), agent.getAgentId(), toolIds.size());
        }
        return agent;
    }

    /**
     * 打开应用时解析助手的运行上下文:校验助手状态,按需补建「该使用者的运行项目」。
     *
     * @return 助手上下文;应用没有助手或助手已停用时返回 null(宿主据此不挂浮窗)
     */
    @Transactional(rollbackFor = Exception.class)
    public AssistantContext prepare(AiApp app, Long userId, String username, boolean preview)
    {
        if (app == null || app.getRuntimeAgentId() == null)
        {
            return null;
        }
        AiAgent agent = aiAgentService.selectAiAgentById(app.getRuntimeAgentId());
        if (agent == null || !AiAgentTypes.isAppRuntime(agent.getAgentType()))
        {
            // 关联异常不是「没有助手」,要让人看见 —— 否则应用会静默失去助手
            throw new ServiceException("应用助手关联异常: appId=" + app.getAppId());
        }
        if (!"0".equals(agent.getStatus()))
        {
            // 停用是运维动作,静默返回 null(不挂浮窗)即可
            return null;
        }
        if (StringUtils.isEmpty(agent.getModelCode()))
        {
            // 没有模型就发不出任何一句话:ChatModelFactory.get(null) 会抛「请选择对话模型」,
            // 而使用者根本没选过模型,看到这个错只会困惑。所以干脆不挂助手。
            // 运维在智能体管理页补上模型后,下次打开应用就会自动出现。
            log.warn("应用助手未绑定模型,本次不挂浮窗(去智能体管理页补 model_code): appId={} agentId={}",
                    app.getAppId(), agent.getAgentId());
            return null;
        }
        Long projectId = ensureRuntimeProject(app, userId, username);
        return new AssistantContext(app.getAppId(), agent.getAgentId(), agent.getAgentName(),
                agent.getAgentDesc(), agent.getIcon(), projectId,
                preview ? SESSION_TYPE_RUNTIME_PREVIEW : SESSION_TYPE_RUNTIME);
    }

    /**
     * 取该使用者的运行项目,没有就补建。
     *
     * <p>项目被历史清理删掉、而 {@code ai_app_runtime} 行还在的情况要能自愈:
     * 此时不能直接把失效的 projectId 返回给前端,重建后更新映射。
     */
    private Long ensureRuntimeProject(AiApp app, Long userId, String username)
    {
        AiAppRuntime usage = aiAppRuntimeMapper.selectByAppAndUser(app.getAppId(), userId);
        if (usage != null)
        {
            AiProject existing = aiProjectMapper.selectAiProjectById(usage.getProjectId());
            if (existing != null && PROJECT_TYPE_RUNTIME.equals(existing.getProjectType()))
            {
                return usage.getProjectId();
            }
            Long rebuilt = createRuntimeProject(app, userId, username);
            aiAppRuntimeMapper.updateProjectId(usage.getId(), rebuilt);
            log.warn("应用运行项目已失效并重建: appId={} userId={} old={} new={}",
                    app.getAppId(), userId, usage.getProjectId(), rebuilt);
            return rebuilt;
        }
        Long projectId = createRuntimeProject(app, userId, username);
        AiAppRuntime created = new AiAppRuntime();
        created.setAppId(app.getAppId());
        created.setUserId(userId);
        created.setProjectId(projectId);
        created.setCreateBy(username);
        aiAppRuntimeMapper.insertAiAppRuntime(created);
        return projectId;
    }

    private Long createRuntimeProject(AiApp app, Long userId, String username)
    {
        AiProject project = new AiProject();
        project.setProjectName(runtimeProjectName(app.getAppName()));
        project.setDescription("「" + app.getAppName() + "」的应用助手运行空间(每个使用者独立)");
        project.setUserId(userId);
        project.setProjectType(PROJECT_TYPE_RUNTIME);
        project.setCreateBy(username);
        aiProjectMapper.insertAiProject(project);
        return project.getProjectId();
    }

    /** 运行项目名。不要与应用同名,否则在库里排查时无法区分。 */
    static String runtimeProjectName(String appName)
    {
        String base = StringUtils.isEmpty(appName) ? "未命名应用" : appName.trim();
        return base + " · 运行空间";
    }

    /** 助手名:与应用同名,但加后缀以便在智能体表里一眼认出是内部助手。 */
    static String agentName(String appName)
    {
        String base = StringUtils.isEmpty(appName) ? "未命名应用" : appName.trim();
        return base + " · 应用助手";
    }

    /**
     * 从创建应用的会话所绑定的主智能体继承模型绑定。
     *
     * <p>助手必须是能跑起来的:没有模型就没有任何能力。拿不到就留空,
     * 由调用方决定是否降级(当前实现是照常创建,只是暂时不可用)。
     */
    private void inheritModelCode(AiAgent agent, String sessionId)
    {
        if (StringUtils.isEmpty(sessionId))
        {
            return;
        }
        try
        {
            List<AiChatSessionAgent> joined = aiChatSessionMapper.selectAgentsBySessionId(sessionId);
            if (joined == null || joined.isEmpty())
            {
                return;
            }
            Long supervisorId = null;
            for (AiChatSessionAgent row : joined)
            {
                if ("supervisor".equals(row.getRole()))
                {
                    supervisorId = row.getAgentId();
                    break;
                }
            }
            if (supervisorId == null)
            {
                supervisorId = joined.get(0).getAgentId();
            }
            AiAgent source = aiAgentService.selectAiAgentById(supervisorId);
            if (source != null)
            {
                agent.setModelCode(source.getModelCode());
                agent.setImageModelCode(source.getImageModelCode());
                agent.setVideoModelCode(source.getVideoModelCode());
                agent.setTtsModelCode(source.getTtsModelCode());
            }
        }
        catch (Exception e)
        {
            log.warn("继承应用搭建智能体的模型绑定失败 sessionId={}: {}", sessionId, e.getMessage());
        }
    }

    /** 把默认工具 code 解析成 tool_id;表里没有的跳过(不因为缺一个工具就让建助手失败)。 */
    private List<Long> resolveDefaultToolIds()
    {
        List<Long> ids = new ArrayList<>();
        for (String code : DEFAULT_TOOL_CODES)
        {
            try
            {
                AiTool tool = aiToolMapper.selectAiToolByCode(code);
                if (tool != null && tool.getToolId() != null && "0".equals(tool.getStatus()))
                {
                    ids.add(tool.getToolId());
                }
            }
            catch (Exception e)
            {
                log.debug("解析默认工具失败 code={}: {}", code, e.getMessage());
            }
        }
        return ids;
    }

    /**
     * 删除应用时清理助手与运行空间。
     *
     * <p>顺序:先删「使用者运行空间」行与运行项目,再删助手本体(含工具绑定)。
     * 运行项目是内部容器,不随用户删除项目而保留 —— 否则会攒下孤儿项目。
     */
    @Transactional(rollbackFor = Exception.class)
    public void removeForDeletedApp(AiApp app)
    {
        if (app == null || app.getAppId() == null)
        {
            return;
        }
        List<AiAppRuntime> runtimes = aiAppRuntimeMapper.selectByAppId(app.getAppId());
        for (AiAppRuntime runtime : runtimes)
        {
            if (runtime.getProjectId() != null)
            {
                aiProjectMapper.deleteAiProjectById(runtime.getProjectId());
            }
        }
        aiAppRuntimeMapper.deleteByAppId(app.getAppId());
        Long agentId = app.getRuntimeAgentId();
        if (agentId != null)
        {
            AiAgent agent = aiAgentService.selectAiAgentById(agentId);
            // 只删自己的助手;类型不对说明数据被人改过,留给人工处理
            if (agent != null && AiAgentTypes.isAppRuntime(agent.getAgentType()))
            {
                aiAgentService.deleteAiAgentById(agentId);
            }
        }
        log.info("应用已删除,助手与运行空间清理完成: appId={} agentId={} runtimes={}",
                app.getAppId(), agentId, runtimes.size());
    }

    /**
     * 助手的运行上下文(宿主据此决定是否挂浮窗、连哪个会话)。
     *
     * @param appId       应用ID
     * @param agentId     助手智能体ID
     * @param agentName   助手名(与应用同名 + 后缀)
     * @param description 助手描述
     * @param icon        助手图标
     * @param projectId   该使用者的运行项目ID(会话/工作区都挂它)
     * @param sessionType 会话类型(app_runtime 正式 / app_runtime_preview 预览)。
     *                    <b>当前只作信息下发</b>:run.create 还没有接收 sessionType 的字段,
     *                    建会话落库是默认的 chat。会话隔离靠 projectId ——
     *                    运行项目是助手专用的,本身就是隔离边界。
     */
    public record AssistantContext(Long appId, Long agentId, String agentName, String description,
                                   String icon, Long projectId, String sessionType)
    {
    }
}
