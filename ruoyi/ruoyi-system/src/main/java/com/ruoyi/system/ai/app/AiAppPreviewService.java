package com.ruoyi.system.ai.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.mapper.AiAppMapper;
import com.ruoyi.system.tool.WorkspaceSandbox;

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

    private final StringRedisTemplate redisTemplate;

    private final AiAppMapper aiAppMapper;

    private final AppBuildDirResolver appBuildDirResolver;

    /** 远端工作区适配;单测直接构造时为 null,走本地路径。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AppWorkspaceService appWorkspaceService;

    public AiAppPreviewService(StringRedisTemplate redisTemplate, AiAppMapper aiAppMapper,
            AppBuildDirResolver appBuildDirResolver)
    {
        this.redisTemplate = redisTemplate;
        this.aiAppMapper = aiAppMapper;
        this.appBuildDirResolver = appBuildDirResolver;
    }

    /**
     * 解析结果:本地文件或远端字节二选一。
     *
     * @param path    本地模式下的文件路径;远端模式为 null
     * @param body    远端模式下的完整字节;本地模式为 null
     */
    public record PreviewFile(Path path, byte[] body, String contentType, long sizeBytes)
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
        if (appWorkspaceService != null && appWorkspaceService.remoteEnabled())
        {
            AppWorkspaceService.PreviewFile remote = appWorkspaceService.readPreview(app, relativePath);
            return new PreviewFile(null, remote.body(), remote.contentType(), remote.body().length);
        }
        Path distRoot = appBuildDirResolver.resolveBuildDir(app);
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
            return new PreviewFile(target, null, contentType(target), Files.size(target));
        }
        catch (IOException e)
        {
            throw new ServiceException("预览文件读取失败: " + e.getMessage());
        }
    }

    /**
     * 票据 → 应用ID(统计用:拿不到就返回 null,不抛)。
     *
     * <p>与 {@link #resolve} 共用同一份票据校验;差别只在「解析失败是正常情况」
     * —— 过期票据、扫描器乱拼的 URL 都会走到这里。
     */
    public Long appIdOfTicket(String ticket)
    {
        try
        {
            return verify(ticket).getAppId();
        }
        catch (RuntimeException e)
        {
            return null;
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

    private static String contentType(Path file)
    {
        return StaticContentTypes.of(file.getFileName().toString());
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
