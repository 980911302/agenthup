package com.ruoyi.system.ai.app;

import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import com.ruoyi.system.domain.AiAppPublish;
import com.ruoyi.system.mapper.AiAppPublishMapper;

/**
 * 应用请求统计(轻量口径:页面访问)。
 *
 * <p><b>为什么只统计页面访问</b>:预览页({@code /ai/app/preview/{ticket}/**})与发布页
 * ({@code /ai/app/site/**})都经过本服务,在这里计数没有额外成本;而数据面
 * (浏览器 → PostgREST)不经过 Java,PostgREST 也只打生命周期日志,想统计表读写
 * 得再加一层代理 —— 那是另一件事,不在这个口径里。
 *
 * <p><b>存储用 Redis 而不是新表</b>:只需要「按天 × 按应用」的计数与 UV,Redis 的
 * INCR + HyperLogLog 正好,省掉一次建表迁移与定时落库;TTL 45 天,够看趋势。
 * 需要长期留存时再落 {@code ai_app_request_stat},口径不变。
 *
 * <p><b>口径</b>:只算「导航请求」(目录、{@code .html}、无扩展名路径),静态资源不计;
 * 只算 2xx/3xx(4xx 大量是扫描器);UA 明确是爬虫的不计。计数失败绝不影响请求本身。
 *
 * @author ruoyi
 */
@Service
public class AppRequestStatService
{
    private static final Logger log = LoggerFactory.getLogger(AppRequestStatService.class);

    private static final String PV_KEY_PREFIX = "ai:app:stat:pv:";
    private static final String UV_KEY_PREFIX = "ai:app:stat:uv:";
    private static final Duration RETENTION = Duration.ofDays(45);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter ISO_DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    /** 明确是爬虫/脚本的 UA:这些会把 404 扫描算成访问,统计里没有意义 */
    private static final String[] BOT_MARKERS = {
            "bot", "crawler", "spider", "headless", "curl", "wget", "python-requests",
            "scrapy", "apache-httpclient", "go-http-client", "java/", "okhttp"
    };

    /** host → appId 的短缓存:发布页每个静态请求都查一次库没必要 */
    private static final Duration HOST_CACHE_TTL = Duration.ofSeconds(60);

    private final StringRedisTemplate redisTemplate;

    private final AiAppPublishMapper aiAppPublishMapper;

    private final AiAppPreviewService aiAppPreviewService;

    private final Map<String, CacheEntry> hostCache = new ConcurrentHashMap<>();

    public AppRequestStatService(StringRedisTemplate redisTemplate, AiAppPublishMapper aiAppPublishMapper,
            AiAppPreviewService aiAppPreviewService)
    {
        this.redisTemplate = redisTemplate;
        this.aiAppPublishMapper = aiAppPublishMapper;
        this.aiAppPreviewService = aiAppPreviewService;
    }

    private record CacheEntry(Long appId, long expireAt)
    {
    }

    /**
     * 记一次访问(异步语义:调用方不感知失败)。
     *
     * @param appId 应用ID;null 直接返回
     * @param ip    客户端 IP,用于 UV(HLL 去重,不存原值)
     * @param ua    User-Agent,用于滤掉爬虫
     */
    public void record(Long appId, String ip, String ua)
    {
        if (appId == null || isBot(ua))
        {
            return;
        }
        String day = LocalDate.now().format(DAY);
        try
        {
            String pvKey = PV_KEY_PREFIX + appId + ":" + day;
            Long pv = redisTemplate.opsForValue().increment(pvKey);
            if (pv != null && pv == 1L)
            {
                redisTemplate.expire(pvKey, RETENTION);
            }
            if (ip != null && !ip.isEmpty())
            {
                String uvKey = UV_KEY_PREFIX + appId + ":" + day;
                redisTemplate.opsForHyperLogLog().add(uvKey, ip);
                if (pv != null && pv == 1L)
                {
                    redisTemplate.expire(uvKey, RETENTION);
                }
            }
        }
        catch (RuntimeException e)
        {
            // 统计是旁路:Redis 抖动不能让页面请求失败
            log.debug("应用访问计数失败: appId={} cause={}", appId, e.getMessage());
        }
    }

    /**
     * 取最近 N 天的访问快照(从旧到新,最后一个是今天)。
     *
     * @param days 天数,1~30
     */
    public Map<String, Object> snapshot(Long appId, int days)
    {
        int safeDays = Math.max(1, Math.min(days, 30));
        List<Map<String, Object>> series = new ArrayList<>();
        long totalPv = 0L;
        for (int offset = safeDays - 1; offset >= 0; offset--)
        {
            LocalDate date = LocalDate.now().minusDays(offset);
            String key = appId + ":" + date.format(DAY);
            long pv = readPv(PV_KEY_PREFIX + key);
            long uv = readUv(UV_KEY_PREFIX + key);
            totalPv += pv;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("date", date.format(ISO_DAY));
            item.put("pv", pv);
            item.put("uv", uv);
            series.add(item);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        Map<String, Object> today = series.isEmpty() ? Map.of() : series.get(series.size() - 1);
        data.put("today", today);
        data.put("days", series);
        data.put("totalPv", totalPv);
        data.put("range", safeDays);
        return data;
    }

    /** 预览票据 → 应用ID(票据无效返回 null,不抛) */
    public Long appIdOfPreviewPath(String path)
    {
        // /ai/app/preview/{ticket}/...
        String[] parts = path.split("/");
        // "", "ai", "app", "preview", ticket, ...
        if (parts.length < 5 || !"preview".equals(parts[3]))
        {
            return null;
        }
        return aiAppPreviewService.appIdOfTicket(parts[4]);
    }

    /** 发布域名 → 应用ID(带 60s 缓存;未发布返回 null) */
    public Long appIdOfHost(String host)
    {
        if (host == null || host.isEmpty())
        {
            return null;
        }
        String normalized = host.trim().toLowerCase(Locale.ROOT);
        int colon = normalized.indexOf(':');
        if (colon > 0)
        {
            normalized = normalized.substring(0, colon);
        }
        CacheEntry cached = hostCache.get(normalized);
        long now = System.currentTimeMillis();
        if (cached != null && cached.expireAt() > now)
        {
            return cached.appId();
        }
        Long appId = null;
        try
        {
            AiAppPublish record = aiAppPublishMapper.selectByDomain(normalized);
            if (record != null && "SUCCEEDED".equals(record.getStatus()))
            {
                appId = record.getAppId();
            }
        }
        catch (RuntimeException e)
        {
            log.debug("发布域名解析失败: host={} cause={}", normalized, e.getMessage());
        }
        hostCache.put(normalized, new CacheEntry(appId, now + HOST_CACHE_TTL.toMillis()));
        return appId;
    }

    /** 只有「导航请求」才计入访问量:目录、index.html、无扩展名路径 */
    public static boolean isNavigation(String path)
    {
        if (path == null || path.isEmpty())
        {
            return true;
        }
        int slash = path.lastIndexOf('/');
        String last = slash >= 0 ? path.substring(slash + 1) : path;
        if (last.isEmpty())
        {
            return true;
        }
        String lower = last.toLowerCase(Locale.ROOT);
        if (lower.startsWith("index.html"))
        {
            return true;
        }
        // 带扩展名的一律当资源(js/css/png/ico/json/svg...)
        int dot = lower.lastIndexOf('.');
        return dot < 0;
    }

    private boolean isBot(String ua)
    {
        if (ua == null || ua.isEmpty())
        {
            return true;
        }
        String lower = ua.toLowerCase(Locale.ROOT);
        for (String marker : BOT_MARKERS)
        {
            if (lower.contains(marker))
            {
                return true;
            }
        }
        return false;
    }

    private long readPv(String key)
    {
        try
        {
            String value = redisTemplate.opsForValue().get(key);
            return value == null ? 0L : Long.parseLong(value);
        }
        catch (RuntimeException e)
        {
            // Redis 不可用 / 值被写坏:按 0 处理,不抛给读接口
            return 0L;
        }
    }

    private long readUv(String key)
    {
        try
        {
            Long size = redisTemplate.opsForHyperLogLog().size(key);
            return size == null ? 0L : size;
        }
        catch (RuntimeException e)
        {
            return 0L;
        }
    }
}
