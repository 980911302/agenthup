package com.ruoyi.web.controller.ai;

import java.io.IOException;
import java.nio.file.Files;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.system.ai.app.AiAppPreviewService;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.service.IAiAppService;

/**
 * 应用 接口(平台前端 / 宿主使用)。
 *
 * <p>控制面三件事:列出我的应用、打开应用(签发数据令牌 + 预览票据)、提供预览静态资源。
 * 应用自己的数据读写不经过本控制器,由数据面(PostgREST)直接承载;契约见 docs/应用模块.md。
 *
 * <p>鉴权:list/open 登录即可调用,属主校验在服务层(应用是个人数据,管理员不放行跨用户访问);
 * preview 因浏览器 iframe 无法带 Authorization 头而匿名放行,凭证就是 URL 里的短时票据
 * (SecurityConfig 有对应白名单与说明)。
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
    private AiAppPreviewService aiAppPreviewService;

    /** 我的应用列表 */
    @GetMapping("/list")
    public TableDataInfo list(AiApp query)
    {
        startPage();
        return getDataTable(aiAppService.selectMyAppList(getUserId(), query));
    }

    /** 打开应用:返回数据令牌、数据面地址与预览入口(入口票据 10 分钟,到期重新调用) */
    @PostMapping("/{appId}/open")
    public AjaxResult open(@PathVariable Long appId)
    {
        return success(aiAppService.openApp(appId, getUserId()));
    }

    /** 当前会话(或其所属项目)绑定的应用;未绑定返回 data=null —— 聊天页据此显示右侧预览 */
    @GetMapping("/by-session/{sessionId}")
    public AjaxResult bySession(@PathVariable String sessionId)
    {
        return success(aiAppService.selectBoundApp(sessionId, getUserId()));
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
        response.setContentLengthLong(file.sizeBytes());
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("Access-Control-Allow-Origin", "*");
        response.setHeader("Content-Security-Policy",
                "sandbox allow-scripts allow-forms allow-popups allow-downloads");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");
        Files.copy(file.path(), response.getOutputStream());
    }
}
