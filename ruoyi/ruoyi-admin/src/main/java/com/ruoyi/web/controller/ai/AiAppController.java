package com.ruoyi.web.controller.ai;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.ai.app.AppBuildService;
import com.ruoyi.system.ai.appdata.AppDataService;
import com.ruoyi.system.ai.app.AppPageBridge;
import com.ruoyi.system.ai.app.AiAppPreviewService;
import com.ruoyi.system.ai.app.AiAppPublishProperties;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.domain.AiAppPublish;
import com.ruoyi.system.service.IAiAppPublishService;
import com.ruoyi.system.service.IAiAppService;
import com.ruoyi.web.controller.ai.dto.AppPublishRequest;

/**
 * 应用 接口(平台前端 / 宿主使用)。
 *
 * <p>控制面四件事:列出我的应用、打开应用(签发数据令牌 + 预览票据)、提供预览静态资源、
 * 发布/下线到公网域名。应用自己的数据读写不经过本控制器,由数据面(PostgREST)直接承载;
 * 契约见 docs/应用模块.md。
 *
 * <p>鉴权:list/open/publish 登录即可调用,属主校验在服务层(应用是个人数据,管理员不放行跨用户访问);
 * preview 与 site 因浏览器 iframe / 公网域名无法带 Authorization 头而匿名放行 —— 凭证分别是
 * URL 里的短时票据 与 域名本身(SecurityConfig 有对应白名单与说明)。
 *
 * @author ruoyi
 */
@RestController
@RequestMapping("/ai/app")
public class AiAppController extends BaseController
{
    @Autowired
    private IAiAppService aiAppService;

    @Autowired
    private IAiAppPublishService aiAppPublishService;

    @Autowired
    private AppBuildService appBuildService;

    @Autowired
    private AppDataService appDataService;

    @Autowired
    private AiAppPreviewService aiAppPreviewService;

    @Autowired
    private AiAppPublishProperties aiAppPublishProperties;

    /** 我的应用列表(顺带回填发布状态,列表页据此显示「已发布」与域名) */
    @GetMapping("/list")
    public TableDataInfo list(AiApp query)
    {
        startPage();
        List<AiApp> apps = aiAppService.selectMyAppList(getUserId(), query);
        aiAppPublishService.attachPublishInfo(apps, getUserId());
        return getDataTable(apps);
    }

    /** 打开应用:返回数据令牌、数据面地址与预览入口(入口票据 10 分钟,到期重新调用) */
    @PostMapping("/{appId}/open")
    public AjaxResult open(@PathVariable Long appId)
    {
        return success(aiAppService.openApp(appId, getUserId()));
    }

    /**
     * 当前会话(或其所属项目)绑定的应用;未绑定返回 data=null —— 聊天页据此显示右侧预览。
     *
     * <p>顺带回填发布状态:宿主面板据此直接显示「已发布」与域名,不必再单独查一次发布接口。
     */
    @GetMapping("/by-session/{sessionId}")
    public AjaxResult bySession(@PathVariable String sessionId)
    {
        AiApp app = aiAppService.selectBoundApp(sessionId, getUserId());
        if (app != null)
        {
            aiAppPublishService.attachPublishInfo(List.of(app), getUserId());
        }
        return success(app);
    }

    /**
     * 发布状态(未发布返回 data=null)。
     *
     * <p>顺带下发 {@code publishEnabled/publishSuffix/domainSuffix}:域名后缀配在服务端
     * (ruoyi.ai.app.publish.domain-suffix),前端不该硬编码,否则换域名要改三端。
     */
    @GetMapping("/{appId}/publish")
    public AjaxResult publishDetail(@PathVariable Long appId)
    {
        AiAppPublish record = aiAppPublishService.selectByAppId(appId, getUserId());
        AjaxResult result = success(record);
        result.put("publishEnabled", aiAppPublishProperties.isEnabled());
        result.put("publishSuffix", aiAppPublishProperties.getDomainSuffix());
        result.put("maxPerUser", aiAppPublishProperties.getMaxPerUser());
        // 发布页是纯静态站点,没有宿主 postMessage 注入、拿不到应用令牌,读数据层的应用
        // 发到公网后必然读不到数据(见 CLAUDE.md 决策 16)。这里把「它到底用没用数据层」
        // 告诉前端,让发布弹层先说清楚,而不是等用户发完了在公网页面上看到一段
        // 给开发者写的报错(data.ts 里那句「请通过平台打开应用」)。
        result.put("usesAppData", hasAppDataTables(appId));
        return result;
    }

    /**
     * 发布到公网域名:把构建产物(app/dist)复制到发布目录并整目录替换旧站点。
     *
     * <p>域名只填前缀(如 {@code my-notes}),完整域名 = 前缀 + 平台后缀;中文/保留字/占用
     * 都会在这里被拒。发布是同步动作(几十毫秒级的文件复制),返回的台账里带
     * {@code verifyStatus/message},表示网关侧探测结论。
     */
    @Log(title = "应用发布", businessType = BusinessType.OTHER)
    @PostMapping("/{appId}/publish")
    public AjaxResult publish(@PathVariable Long appId, @RequestBody(required = false) AppPublishRequest body)
    {
        String domain = body == null ? null : body.getDomain();
        AiAppPublish record = aiAppPublishService.publish(appId, getUserId(), getUsername(), domain);
        return success(record);
    }

    /**
     * 重新构建:在应用工作区执行 {@code sh check.sh build}。
     *
     * <p>预览面板右上角那个按钮用它。此前那里是 reload iframe —— 对「我改完了想看最新效果」
     * 没用,产物没变 reload 多少次都一样;真正要做的是重新跑一次构建。
     *
     * <p><b>构建失败不是 500</b>:脚本的退出码与日志原样回给前端显示,让人直接看到哪一步挂了。
     * 只有「应用不存在 / 不是归属人 / 没有源码目录」这类前置问题才抛异常。
     */
    @Log(title = "应用重新构建", businessType = BusinessType.OTHER)
    @PostMapping("/{appId}/build")
    public AjaxResult build(@PathVariable Long appId)
    {
        AiApp app = aiAppService.selectAiAppById(appId);
        if (app == null)
        {
            throw new ServiceException("应用不存在或无权访问");
        }
        if (!getUserId().equals(app.getOwnerUserId()))
        {
            throw new ServiceException("只有应用归属人可以重新构建");
        }
        return success(appBuildService.build(app));
    }

    /**
     * 这个应用有没有建过数据表。
     *
     * <p>判据用「有没有表」而不是扫源码:模版自带 src/data.ts,文件存在并不代表用了。
     * app-data 整套没部署时 listTables 会抛异常 —— 那种环境根本谈不上「发布后数据不可用」,
     * 吞掉返回 false,不要为此弹一个没意义的警告。
     */
    private boolean hasAppDataTables(Long appId)
    {
        try
        {
            return appId != null && !appDataService.listTables(appId).isEmpty();
        }
        catch (Exception e)
        {
            return false;
        }
    }

    /** 下线:删除发布台账与发布目录,域名随之释放给别的应用 */
    @Log(title = "应用下线", businessType = BusinessType.OTHER)
    @PostMapping("/{appId}/unpublish")
    public AjaxResult unpublish(@PathVariable Long appId)
    {
        return success(aiAppPublishService.unpublish(appId, getUserId(), getUsername()));
    }

    /**
     * 已发布站点的静态资源(公网匿名访问)。
     *
     * <p>域名 → 应用 的解析靠请求 Host(网关泛域名站点按原样透传 Host),路径就是站点内相对路径:
     * {@code https://demo.zhanglinlin.top/assets/x.js → /ai/app/site/assets/x.js + Host: demo.zhanglinlin.top}。
     * 找不到站点/文件一律 404(而不是 500),避免把内部细节暴露给公网。
     */
    @GetMapping({ "/site", "/site/{*path}" })
    public void site(HttpServletRequest request, HttpServletResponse response,
            @PathVariable(value = "path", required = false) String path)
            throws IOException
    {
        IAiAppPublishService.PublishedFile file;
        try
        {
            file = aiAppPublishService.resolvePublishedFile(request.getServerName(), path);
        }
        catch (ServiceException e)
        {
            file = null;
        }
        if (file == null)
        {
            response.reset();
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            response.setContentType("text/html; charset=utf-8");
            response.getWriter().write("<!doctype html><meta charset=\"utf-8\">"
                    + "<title>404</title><h1>404</h1><p>这个地址没有对应的应用站点。</p>");
            return;
        }
        response.reset();
        response.setContentType(file.contentType());
        boolean inject = AppPageBridge.isHtml(file.contentType());
        byte[] body = inject ? AppPageBridge.injectHtml(Files.readAllBytes(file.path())) : null;
        response.setContentLengthLong(inject ? body.length : file.sizeBytes());
        response.setHeader("Cache-Control", file.immutable()
                ? "public, max-age=31536000, immutable"
                : "no-cache");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");
        if (inject)
        {
            response.getOutputStream().write(body);
        }
        else
        {
            Files.copy(file.path(), response.getOutputStream());
        }
    }

    /**
     * 预览静态资源(从应用工作区 app/dist 提供)。
     *
     * <p>响应统一带 {@code Content-Security-Policy: sandbox}:即使预览地址被直接打开
     * (不在宿主 iframe 里)也会运行在不透明源,拿不到平台会话与存储。
     *
     * <p>响应同时放行 CORS:沙箱文档是不透明源,Vite 产物的
     * {@code <script type="module" crossorigin>} 与 CSS/字体都按跨域加载,
     * 不放行会被浏览器拦截、页面白屏(资源就是应用自己的文件,放行无害)。
     */
    @GetMapping("/preview/{ticket}/{*path}")
    public void preview(@PathVariable String ticket, @PathVariable String path, HttpServletResponse response)
            throws IOException
    {
        AiAppPreviewService.PreviewFile file = aiAppPreviewService.resolve(ticket, path);
        response.reset();
        response.setContentType(file.contentType());
        // 页面桥:只注 HTML,注入后长度变了,不能再报文件原大小
        boolean inject = AppPageBridge.isHtml(file.contentType());
        byte[] body = inject ? AppPageBridge.injectHtml(Files.readAllBytes(file.path())) : null;
        response.setContentLengthLong(inject ? body.length : file.sizeBytes());
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("Access-Control-Allow-Origin", "*");
        response.setHeader("Content-Security-Policy",
                "sandbox allow-scripts allow-forms allow-popups allow-downloads");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");
        if (inject)
        {
            response.getOutputStream().write(body);
        }
        else
        {
            Files.copy(file.path(), response.getOutputStream());
        }
    }
}
