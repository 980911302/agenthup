package com.ruoyi.web.core.filter;

import java.io.IOException;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.ruoyi.system.ai.app.AppRequestStatService;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 应用页面访问计数。
 *
 * <p>预览页与发布页的**每一个**请求都会经过这里(它们在同一个 Spring 应用里),所以在
 * 这里计数不需要额外的网关注入。三条克制:
 * <ul>
 *   <li>只认 {@code /ai/app/preview/**} 与 {@code /ai/app/site/**},别的一概不碰;</li>
 *   <li>只算「导航请求」(见 {@link AppRequestStatService#isNavigation}),静态资源不计,
 *       否则一次打开会被算成十几个 PV;</li>
 *   <li>在 {@code chain.doFilter} **之后**再看状态码:4xx/5xx 不计 —— 现网日志里
 *       211 条请求有 211 个 404,全是扫描器。</li>
 * </ul>
 *
 * <p>计数失败只写 debug 日志:统计是旁路,不能影响页面本身。
 *
 * @author ruoyi
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class AppRequestStatFilter extends OncePerRequestFilter
{
    private static final String PREVIEW_PREFIX = "/ai/app/preview/";
    private static final String SITE_PREFIX = "/ai/app/site";

    private final AppRequestStatService statService;

    public AppRequestStatFilter(AppRequestStatService statService)
    {
        this.statService = statService;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request)
    {
        String path = request.getRequestURI();
        if (path == null)
        {
            return true;
        }
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && path.startsWith(context))
        {
            path = path.substring(context.length());
        }
        return !(path.startsWith(PREVIEW_PREFIX) || path.startsWith(SITE_PREFIX));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException
    {
        chain.doFilter(request, response);
        try
        {
            int status = response.getStatus();
            if (status >= 400)
            {
                return;
            }
            String path = request.getRequestURI();
            String context = request.getContextPath();
            if (context != null && !context.isEmpty() && path.startsWith(context))
            {
                path = path.substring(context.length());
            }
            if (!AppRequestStatService.isNavigation(path))
            {
                return;
            }
            Long appId = path.startsWith(PREVIEW_PREFIX)
                    ? statService.appIdOfPreviewPath(path)
                    : statService.appIdOfHost(request.getServerName());
            if (appId != null)
            {
                statService.record(appId, clientIp(request), request.getHeader("User-Agent"));
            }
        }
        catch (RuntimeException ignored)
        {
            // 统计永远不能影响响应
        }
    }

    /** 取真实客户端 IP:发布走网关时 X-Forwarded-For 才有意义 */
    private String clientIp(HttpServletRequest request)
    {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isEmpty())
        {
            int comma = forwarded.indexOf(',');
            return (comma > 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        String real = request.getHeader("X-Real-IP");
        if (real != null && !real.isEmpty())
        {
            return real.trim();
        }
        return request.getRemoteAddr();
    }
}
