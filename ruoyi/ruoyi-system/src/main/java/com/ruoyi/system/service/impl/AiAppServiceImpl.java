package com.ruoyi.system.service.impl;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.StringUtils;
import com.ruoyi.system.ai.app.AiAppAssistantService;
import com.ruoyi.system.ai.app.AiAppOpenResult;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.system.ai.app.AiAppPreviewService;
import com.ruoyi.system.ai.app.AppWorkspaceService;
import com.ruoyi.system.ai.appdata.AppDataProperties;
import com.ruoyi.system.ai.appdata.AppDataService;
import com.ruoyi.system.ai.appdata.AppDataToken;
import com.ruoyi.system.ai.session.SessionAccessGuard;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.domain.AiAppTemplate;
import com.ruoyi.system.domain.AiChatSession;
import com.ruoyi.system.mapper.AiAppMapper;
import com.ruoyi.system.service.IAiAppService;
import com.ruoyi.system.service.IAiAppPublishService;
import com.ruoyi.system.service.IAiAppTemplateService;
import com.ruoyi.system.tool.AiToolProperties;
import com.ruoyi.system.tool.WorkspaceSandbox;
import com.ruoyi.system.tool.WorkspaceScopeService;

/**
 * 应用 服务层实现:解析绑定 → 未绑定则用默认模版创建。
 *
 * <p>创建流程(全部成功才对外生效):
 * <ol>
 *   <li>取默认模版并读出包体;</li>
 *   <li>插入 ai_app(绑定会话或项目,快照模版 code/version);</li>
 *   <li>供给数据空间(appDataService.provision → Postgres schema/角色);</li>
 *   <li>解包脚手架到工作区 {@code app/}(已有 index.html 不覆盖),写入 {@code agenthub.app.json};</li>
 *   <li>任一步失败:物理删行并抛出,释放会话/项目唯一键(磁盘残留无害,下次重试会补写配置)。</li>
 * </ol>
 *
 * <p><b>刻意不加 @Transactional</b>:解析要在拿到条带锁之后重新查询绑定,才能看到
 * 前一个持锁者的提交(事务快照会把它挡在外面);单条 insert + 显式补偿足够。
 * 同一实例内用按键分条带锁防并发首用;跨实例的极端并发由两个唯一键兜底。
 *
 * @author ruoyi
 */
@Service
public class AiAppServiceImpl implements IAiAppService
{
    private static final Logger log = LoggerFactory.getLogger(AiAppServiceImpl.class);

    /** 应用脚手架在工作区内的固定目录(模板 AGENTS.md 的约定:应用位于工作区的 app/ 目录) */
    public static final String APP_DIR = "app";

    /** 运行期配置文件(平台写入,应用只读) */
    public static final String APP_CONFIG_FILE = "agenthub.app.json";

    private static final String DEFAULT_APP_NAME = "未命名应用";

    private static final int MAX_APP_NAME_LENGTH = 100;

    /** 描述列 varchar(500):超长直接截断,别让一次工具调用把插入打回 */
    private static final int MAX_DESCRIPTION_LENGTH = 500;

    /** 按键分条带加锁的条带数:同一会话/项目的并发首次解析只允许一个走到创建 */
    private static final int LOCK_STRIPES = 64;

    private final Object[] locks = new Object[LOCK_STRIPES];

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private AiAppMapper aiAppMapper;

    @Autowired
    private SessionAccessGuard sessionAccessGuard;

    @Autowired
    private IAiAppTemplateService aiAppTemplateService;

    @Autowired
    private AppDataService appDataService;

    @Autowired
    private AppDataProperties appDataProperties;

    @Autowired
    private AiAppPreviewService aiAppPreviewService;

    @Autowired
    private WorkspaceScopeService workspaceScopeService;

    @Autowired
    private AppWorkspaceService appWorkspaceService;

    @Autowired
    private AiToolProperties aiToolProperties;

    @Autowired
    private AiAppAssistantService aiAppAssistantService;

    @Autowired
    private IAiAppPublishService aiAppPublishService;

    public AiAppServiceImpl()
    {
        for (int i = 0; i < LOCK_STRIPES; i++)
        {
            locks[i] = new Object();
        }
    }

    @Override
    public AiApp resolveForSession(String sessionId, Long userId, String username, boolean admin)
    {
        return resolveForSession(sessionId, userId, username, admin, null, null);
    }

    @Override
    public AiApp resolveForSession(String sessionId, Long userId, String username, boolean admin,
            String preferredName, String description)
    {
        AiChatSession session = sessionAccessGuard.requireOwned(sessionId, userId, admin);
        String lockKey = session.getProjectId() != null
                ? "project-" + session.getProjectId() : "session-" + session.getSessionId();
        synchronized (locks[Math.floorMod(lockKey.hashCode(), LOCK_STRIPES)])
        {
            AiApp existing = findBound(session);
            if (existing == null)
            {
                return createForSession(session, username, preferredName, description);
            }
            return renameIfNeeded(existing, preferredName, description, username);
        }
    }

    /**
     * 应用改名(只在名称/描述确实变了时写库)。
     *
     * <p>刻意不校验重名:应用是个人数据,同名不影响任何路由(域名唯一性由发布台账保证)。
     */
    private AiApp renameIfNeeded(AiApp app, String preferredName, String description, String username)
    {
        boolean nameChanged = StringUtils.isNotEmpty(preferredName) && !preferredName.equals(app.getAppName());
        boolean descChanged = description != null && !description.equals(app.getDescription());
        if (!nameChanged && !descChanged)
        {
            return app;
        }
        AiApp update = new AiApp();
        update.setAppId(app.getAppId());
        if (nameChanged)
        {
            update.setAppName(appName(preferredName));
        }
        if (descChanged)
        {
            update.setDescription(StringUtils.substring(description, 0, MAX_DESCRIPTION_LENGTH));
        }
        update.setUpdateBy(username);
        aiAppMapper.updateAiApp(update);
        if (nameChanged)
        {
            app.setAppName(update.getAppName());
        }
        if (descChanged)
        {
            app.setDescription(update.getDescription());
        }
        log.info("应用改名: appId={} name={} by={}", app.getAppId(), app.getAppName(), username);
        return app;
    }

    @Override
    public AiApp selectAiAppById(Long appId)
    {
        return appId == null ? null : aiAppMapper.selectAiAppById(appId);
    }

    @Override
    public AiApp selectBoundApp(String sessionId, Long userId)
    {
        // 会话还不存在(新对话未发送)不需要报错:聊天页只想知道"有没有绑定应用"
        AiChatSession session = sessionAccessGuard.requireOwnedIfExists(sessionId, userId, false);
        return session == null ? null : findBound(session);
    }

    @Override
    public List<AiApp> selectMyAppList(Long userId, AiApp query)
    {
        AiApp condition = query == null ? new AiApp() : query;
        condition.setOwnerUserId(userId);
        return aiAppMapper.selectAiAppList(condition);
    }

    @Override
    public AiAppOpenResult openApp(Long appId, Long userId)
    {
        AiApp app = appId == null ? null : aiAppMapper.selectAiAppById(appId);
        if (app == null || userId == null)
        {
            throw new ServiceException("应用不存在或无权访问");
        }
        // **同平台已登录用户都能打开**(按 appId,靠分享链接传播)。
        // 依据:应用是「一个应用一份代码/一份构建产物」,数据面按调用者签发令牌
        // (mintToken 的 sub 就是当前用户),所以「用它身份」这件事天然成立;
        // 归属人与非归属人的差别只在于**能不能做搭建侧动作**(发布等),由 owner 标记下发。
        boolean owner = userId.equals(app.getOwnerUserId());
        // 令牌用途:归属人看的是搭建中的预览(preview),别人用的是正式数据(release)。
        // mode 当前只写进 JWT claims、服务端不据此收窄权限,留着是为了以后接行级策略。
        String tokenMode = owner ? "preview" : "release";
        AppDataToken token = appDataService.mintToken(app.getAppId(), userId, tokenMode);
        String ticket = aiAppPreviewService.issueTicket(app.getAppId(), userId);
        // 应用内助手:每人一个运行项目/会话,所以助手按**调用者**解析,不是按归属人。
        AiAppOpenResult.Assistant assistant = null;
        try
        {
            AiAppAssistantService.AssistantContext ctx =
                    aiAppAssistantService.prepare(app, userId, currentUsername(app), true);
            if (ctx != null)
            {
                assistant = new AiAppOpenResult.Assistant(ctx.agentId(), ctx.agentName(),
                        ctx.description(), ctx.icon(), ctx.projectId(), ctx.sessionType());
            }
        }
        catch (RuntimeException e)
        {
            // 助手是增强能力:关联异常不该让「打开应用」整体失败
            log.warn("解析应用助手失败,本次不挂助手: appId={} userId={} cause={}",
                    app.getAppId(), userId, e.getMessage());
        }
        return new AiAppOpenResult(app.getAppId(), app.getAppName(), token.token(),
                appDataProperties.getPublicUrl(), AppDataService.schemaName(app.getAppId()),
                token.expiresAtEpochSeconds(), "/ai/app/preview/" + ticket + "/index.html",
                owner, assistant);
    }

    // ==================== 级联删除(会话/项目被删) ====================

    @Override
    public void deleteAppBoundToSession(String sessionId)
    {
        if (StringUtils.isEmpty(sessionId))
        {
            return;
        }
        AiApp app;
        try
        {
            app = aiAppMapper.selectAiAppBySessionId(sessionId);
        }
        catch (RuntimeException e)
        {
            log.warn("按会话查应用失败,跳过级联删除: sessionId={} cause={}", sessionId, e.getMessage());
            return;
        }
        removeAppCompletely(app, "会话删除");
    }

    @Override
    public void deleteAppBoundToProject(Long projectId)
    {
        if (projectId == null)
        {
            return;
        }
        AiApp app;
        try
        {
            app = aiAppMapper.selectAiAppByProjectId(projectId);
        }
        catch (RuntimeException e)
        {
            log.warn("按项目查应用失败,跳过级联删除: projectId={} cause={}", projectId, e.getMessage());
            return;
        }
        removeAppCompletely(app, "项目删除");
    }

    /**
     * 彻底删除一个应用及其所有衍生资源。
     *
     * <p>顺序有讲究:先切外部资源(数据空间 / 发布站点 / 助手与运行空间),最后删应用行。
     * 反过来的话,一旦中间失败就再也找不到 appId,孤儿资源永远清不掉 ——
     * 而应用行留着至少还能靠重试补一刀。
     *
     * <p>每一步单独 try/catch:删目录或 drop schema 失败不该挡住其它步骤,
     * 但都要留日志(静默吞掉就会变成「空间还在、应用没了」的谜团)。
     */
    private void removeAppCompletely(AiApp app, String reason)
    {
        if (app == null || app.getAppId() == null)
        {
            return;
        }
        Long appId = app.getAppId();
        try
        {
            // 1) 助手 + 各使用者的运行空间 + 运行项目
            aiAppAssistantService.removeForDeletedApp(app);
        }
        catch (RuntimeException e)
        {
            log.warn("清理应用助手失败: appId={} reason={} cause={}", appId, reason, e.getMessage());
        }
        try
        {
            // 2) 已发布站点(物理删行 + 删目录;未发布则静默)
            aiAppPublishService.unpublishForDeletedApp(appId);
        }
        catch (RuntimeException e)
        {
            log.warn("下线已发布站点失败: appId={} cause={}", appId, e.getMessage());
        }
        try
        {
            // 3) 数据空间:drop schema(含其中的表)并删除应用角色
            appDataService.dropAppData(appId);
        }
        catch (RuntimeException e)
        {
            log.warn("回收应用数据空间失败: appId={} cause={}", appId, e.getMessage());
        }
        try
        {
            // 4) 应用行。用物理删:唯一键 uk_ai_app_session/uk_ai_app_project 是占位用的,
            //    软删会让「同一会话再也建不了新应用」。
            aiAppMapper.deletePhysicalById(appId);
            log.info("应用已随{}彻底删除: appId={} appName={}", reason, appId, app.getAppName());
        }
        catch (RuntimeException e)
        {
            log.warn("删除应用行失败: appId={} cause={}", appId, e.getMessage());
        }
    }

    /** 当前登录用户名;非 Web 上下文(如单测)退化成应用的创建者。 */
    private String currentUsername(AiApp app)
    {
        try
        {
            String name = SecurityUtils.getUsername();
            if (StringUtils.isNotEmpty(name))
            {
                return name;
            }
        }
        catch (Exception ignored)
        {
            // 无登录态,走下面的兜底
        }
        return app.getCreateBy();
    }

    // ==================== 内部 ====================

    private AiApp findBound(AiChatSession session)
    {
        return session.getProjectId() != null
                ? aiAppMapper.selectAiAppByProjectId(session.getProjectId())
                : aiAppMapper.selectAiAppBySessionId(session.getSessionId());
    }

    private AiApp createForSession(AiChatSession session, String username, String preferredName, String description)
    {
        AiAppTemplate template = aiAppTemplateService.selectDefaultTemplate();
        if (template == null)
        {
            throw new ServiceException("还没有可用的默认应用模版:请先在「应用模版」中上传模版、设为默认且状态为正常");
        }
        byte[] packageBytes = aiAppTemplateService.readPackage(template.getTemplateId());

        AiApp app = new AiApp();
        // 名称优先用模型/用户对齐过的名字;没有才退回会话标题(用户那句原话,只作兜底)
        app.setAppName(appName(StringUtils.isNotEmpty(preferredName) ? preferredName : session.getTitle()));
        app.setDescription(StringUtils.substring(description, 0, MAX_DESCRIPTION_LENGTH));
        app.setOwnerUserId(session.getUserId());
        if (session.getProjectId() != null)
        {
            app.setProjectId(session.getProjectId());
        }
        else
        {
            app.setSessionId(session.getSessionId());
        }
        app.setTemplateId(template.getTemplateId());
        app.setTemplateCode(template.getTemplateCode());
        app.setTemplateVersion(template.getVersion());
        app.setCreateBy(username);
        app.setUpdateBy(username);
        aiAppMapper.insertAiApp(app);

        try
        {
            // 数据空间先就绪:否则随后的建表工具立刻不可用
            appDataService.provision(app.getAppId());
            installTemplate(packageBytes, session, app);
            // 应用内助手:一个应用一个,随应用一起诞生。失败不阻断应用本身 ——
            // 助手是增强能力,不该让「应用建不出来」;用户可在之后重新触发。
            try
            {
                aiAppAssistantService.ensureAgent(app, session.getSessionId(),
                        session.getUserId(), username);
            }
            catch (RuntimeException e)
            {
                log.warn("应用助手创建失败(应用本身可用,不阻断): appId={} cause={}",
                        app.getAppId(), e.getMessage());
            }
        }
        catch (RuntimeException e)
        {
            // 应用从未对外生效:物理删行释放唯一键;磁盘上的 app/ 目录留下无害,
            // 重试时按「已有 index.html 不覆盖」跳过解包并补写配置。
            // 助手可能已建成(它自带事务),这里一并清掉,避免留下孤儿智能体。
            try
            {
                aiAppAssistantService.removeForDeletedApp(app);
            }
            catch (RuntimeException cleanupError)
            {
                log.warn("回滚应用助手失败,可能残留孤儿助手: appId={} cause={}",
                        app.getAppId(), cleanupError.getMessage());
            }
            aiAppMapper.deletePhysicalById(app.getAppId());
            log.warn("应用创建失败已回滚: appId={} sessionId={} cause={}",
                    app.getAppId(), session.getSessionId(), e.getMessage());
            throw e;
        }
        log.info("应用已创建并绑定: appId={} sessionId={} projectId={} template={}@{}",
                app.getAppId(), app.getSessionId(), app.getProjectId(),
                app.getTemplateCode(), app.getTemplateVersion());
        return app;
    }

    /** 解包脚手架 + 写运行期配置;工作区根按会话作用域解析(挂项目时即项目工作区)。 */
    private void installTemplate(byte[] packageBytes, AiChatSession session, AiApp app)
    {
        try
        {
            byte[] configBytes = appConfigBytes(app);
            // 执行型工具在远端时,工作区在云电脑节点上:本地写进去的模板谁也看不见。
            // 远端分支由 AppWorkspaceService 走 /ws/import + /ws/write 落到同一 key。
            if (appWorkspaceService != null && appWorkspaceService.remoteEnabled())
            {
                appWorkspaceService.installTemplate(app, packageBytes, configBytes);
                return;
            }
            Path workspaceRoot = workspaceScopeService.resolveRoot(aiToolProperties, session.getSessionId(), true);
            Path appDir = WorkspaceSandbox.resolveSafe(workspaceRoot, APP_DIR);
            Files.createDirectories(appDir);
            if (!Files.exists(appDir.resolve("index.html")))
            {
                unpack(packageBytes, appDir);
            }
            else
            {
                log.info("工作区已存在应用文件,跳过解包仅补写配置: appId={} dir={}", app.getAppId(), appDir);
            }
            Files.write(appDir.resolve(APP_CONFIG_FILE), configBytes);
        }
        catch (IOException e)
        {
            throw new ServiceException("应用脚手架写入工作区失败: " + e.getMessage());
        }
        catch (SecurityException e)
        {
            throw new ServiceException("应用脚手架写入被拒绝: " + e.getMessage());
        }
    }

    /** 解包(路径逐条过沙箱校验,zip-slip/符号链接直接拒绝)。 */
    private void unpack(byte[] packageBytes, Path appDir) throws IOException
    {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(packageBytes), StandardCharsets.UTF_8))
        {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null)
            {
                String name = entry.getName() == null ? "" : entry.getName().replace('\\', '/');
                if (name.isBlank() || name.startsWith("__MACOSX/") || name.endsWith(".DS_Store"))
                {
                    continue;
                }
                Path target = WorkspaceSandbox.resolveSafe(appDir, name);
                if (name.endsWith("/"))
                {
                    Files.createDirectories(target);
                    continue;
                }
                Files.createDirectories(target.getParent());
                Files.copy(zip, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** 写 agenthub.app.json 的字节:appId 供应用侧/宿主识别;apiBase 待数据接口开放后由平台改写。 */
    private byte[] appConfigBytes(AiApp app) throws IOException
    {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("appId", String.valueOf(app.getAppId()));
        config.put("apiBase", "");
        config.put("templateCode", app.getTemplateCode());
        config.put("templateVersion", app.getTemplateVersion());
        try
        {
            String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(config);
            return (json + "\n").getBytes(StandardCharsets.UTF_8);
        }
        catch (JsonProcessingException e)
        {
            throw new IOException("运行期配置序列化失败: " + e.getMessage(), e);
        }
    }

    private static String appName(String title)
    {
        if (StringUtils.isEmpty(title))
        {
            return DEFAULT_APP_NAME;
        }
        String name = title.trim();
        if (name.isEmpty())
        {
            return DEFAULT_APP_NAME;
        }
        return name.length() > MAX_APP_NAME_LENGTH ? name.substring(0, MAX_APP_NAME_LENGTH) : name;
    }
}
