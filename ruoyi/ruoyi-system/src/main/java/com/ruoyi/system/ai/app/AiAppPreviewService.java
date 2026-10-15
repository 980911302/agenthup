package com.ruoyi.system.ai.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.mapper.AiAppMapper;
import com.ruoyi.system.service.impl.AiAppServiceImpl;
import com.ruoyi.system.tool.AiToolProperties;
import com.ruoyi.system.tool.WorkspaceSandbox;
import com.ruoyi.system.tool.WorkspaceScopeService;

/**
 * 应用预览:短时票据 + 从工作区 {@code app/dist/} 提供静态文件。
 *
 * <p>为什么用票据而不是 JWT 头:iframe 加载页面与子资源时浏览器不会带自定义头,
 * URL 又放不下长期凭证 —— 与 WebSocket 握手同一条思路,签一张 10 分钟、绑定应用的
 * 票据放进路径(可重复使用,页面 + 资源共用一张)。票据到期后宿主重新 open 换新。
 *
 * <p>安全:票据只对单个应用有效;静态文件逐条过 {@link WorkspaceSandbox#resolveSafe}
 * (拒绝穿越与符号链接);响应由控制器统一加 {@code Content-Security-Policy: sandbox},
 * 即使被直接打开(非 iframe)也在不透明源里运行,拿不到平台会话。
 *
 * @author ruoyi
 */
@Service
public class AiAppPreviewService
{
    private static final Logger log = LoggerFactory.getLogger(AiAppPreviewService.class);

    private static final String TICKET_KEY_PREFIX = "ai:app:preview-ticket:";

    /** 票据有效期:够页面加载与调试,短到泄露了也不痛 */
    private static final long TICKET_TTL_SECONDS = 600;

    private static final String BUILD_DIR = AiAppServiceImpl.APP_DIR + "/dist";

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
            Map.entry("ico", "image/x-icon"),
            Map.entry("woff", "font/woff"),
            Map.entry("woff2", "font/woff2"),
            Map.entry("ttf", "font/ttf"),
            Map.entry("txt", "text/plain; charset=utf-8"),
            Map.entry("wasm", "application/wasm"));

    private final StringRedisTemplate redisTemplate;

    private final AiAppMapper aiAppMapper;

    private final WorkspaceScopeService workspaceScopeService;

    private final AiToolProperties aiToolProperties;

    public AiAppPreviewService(StringRedisTemplate redisTemplate, AiAppMapper aiAppMapper,
            WorkspaceScopeService workspaceScopeService, AiToolProperties aiToolProperties)
    {
        this.redisTemplate = redisTemplate;
        this.aiAppMapper = aiAppMapper;
        this.workspaceScopeService = workspaceScopeService;
        this.aiToolProperties = aiToolProperties;
    }

    /** 解析结果:文件、内容类型与大小 */
    public record PreviewFile(Path path, String contentType, long sizeBytes)
    {
    }

    /** 签一张预览票据(绑定应用;由 open 接口在属主校验之后调用) */
    public String issueTicket(Long appId, Long userId)
    {
        String ticket = UUID.randomUUID().toString().replace("-", "");
        Ticket claims = new Ticket(appId, userId, System.currentTimeMillis() + TICKET_TTL_SECONDS * 1000L);
        try
        {
            redisTemplate.opsForValue().set(TICKET_KEY_PREFIX + ticket,
                    JSON.toJSONString(claims), Duration.ofSeconds(TICKET_TTL_SECONDS));
            return ticket;
        }
        catch (RuntimeException e)
        {
            log.error("签发应用预览票据失败: appId={}", appId, e);
            throw new ServiceException("预览暂不可用,请稍后重试");
        }
    }

    /** 按票据解析预览文件;票据无效/过期、应用不存在、路径越界、无构建产物都给出明确错误 */
    public PreviewFile resolve(String ticket, String relativePath)
    {
        Ticket claims = verify(ticket);
        AiApp app = aiAppMapper.selectAiAppById(claims.getAppId());
        if (app == null)
        {
            throw new ServiceException("应用不存在");
        }
        Path distRoot = resolveBuildDir(app);
        Path target;
        try
        {
            target = WorkspaceSandbox.resolveSafe(distRoot, relativePath == null ? "" : relativePath);
        }
        catch (SecurityException e)
        {
            throw new ServiceException("非法的预览路径");
        }
        catch (IOException e)
        {
            throw new ServiceException("预览文件解析失败: " + e.getMessage());
        }
        if (Files.isDirectory(target))
        {
            target = target.resolve("index.html");
        }
        if (!Files.isRegularFile(target))
        {
            throw new ServiceException("预览文件不存在: " + relativePath);
        }
        try
        {
            return new PreviewFile(target, contentType(target), Files.size(target));
        }
        catch (IOException e)
        {
            throw new ServiceException("预览文件读取失败: " + e.getMessage());
        }
    }

    // ==================== 内部 ====================

    private Ticket verify(String ticket)
    {
        if (ticket == null || ticket.length() != 32)
        {
            throw new ServiceException("预览票据无效或已过期,请重新打开应用");
        }
        String payload;
        try
        {
            payload = redisTemplate.opsForValue().get(TICKET_KEY_PREFIX + ticket);
        }
        catch (RuntimeException e)
        {
            log.warn("读取应用预览票据失败", e);
            throw new ServiceException("预览暂不可用,请稍后重试");
        }
        if (payload == null)
        {
            throw new ServiceException("预览票据无效或已过期,请重新打开应用");
        }
        Ticket claims = JSON.parseObject(payload, Ticket.class);
        if (claims == null || claims.getAppId() == null || claims.getExpiresAt() < System.currentTimeMillis())
        {
            throw new ServiceException("预览票据无效或已过期,请重新打开应用");
        }
        return claims;
    }

    /** 构建产物目录:应用绑项目用项目工作区,否则用会话工作区(与工具侧同一套解析) */
    private Path resolveBuildDir(AiApp app)
    {
        try
        {
            Path appRoot = app.getProjectId() != null
                    ? workspaceScopeService.resolveProjectRoot(aiToolProperties, app.getProjectId(), false)
                    : workspaceScopeService.resolveRoot(aiToolProperties, app.getSessionId(), false);
            Path dist = WorkspaceSandbox.resolveSafe(appRoot, BUILD_DIR);
            if (!Files.isDirectory(dist))
            {
                throw new ServiceException(
                        "应用还没有构建产物:让搭建智能体在工作区执行 sh check.sh build 生成 app/dist 后再预览");
            }
            return dist;
        }
        catch (IOException e)
        {
            throw new ServiceException("应用工作区不可用: " + e.getMessage());
        }
        catch (SecurityException e)
        {
            throw new ServiceException("应用工作区路径非法");
        }
    }

    private static String contentType(Path file)
    {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        return CONTENT_TYPES.getOrDefault(ext, "application/octet-stream");
    }

    /** 票据载荷(fastjson2 需要默认构造 + getter/setter) */
    public static class Ticket
    {
        private Long appId;

        private Long userId;

        private long expiresAt;

        public Ticket()
        {
        }

        public Ticket(Long appId, Long userId, long expiresAt)
        {
            this.appId = appId;
            this.userId = userId;
            this.expiresAt = expiresAt;
        }

        public Long getAppId()
        {
            return appId;
        }

        public void setAppId(Long appId)
        {
            this.appId = appId;
        }

        public Long getUserId()
        {
            return userId;
        }

        public void setUserId(Long userId)
        {
            this.userId = userId;
        }

        public long getExpiresAt()
        {
            return expiresAt;
        }

        public void setExpiresAt(long expiresAt)
        {
            this.expiresAt = expiresAt;
        }
    }
}
