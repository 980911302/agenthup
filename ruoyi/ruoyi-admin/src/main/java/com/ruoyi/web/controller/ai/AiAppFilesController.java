package com.ruoyi.web.controller.ai;

import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.ai.app.AppFileService;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.service.IAiAppService;

/**
 * 应用源码的只读浏览(「更多 → 文件」),仅归属人。
 *
 * <p>为什么只读:应用是智能体写出来的,人在这里改一行、模型不知道,下次它重写文件就又没了 ——
 * 真正的修改通道是对话。这里只是「看清楚它到底写了什么」。
 *
 * @author ruoyi
 */
@RestController
@RequestMapping("/ai/app/{appId}/files")
public class AiAppFilesController extends BaseController
{
    @Autowired
    private IAiAppService aiAppService;

    @Autowired
    private AppFileService appFileService;

    /** 源码树(一次返回,跳过 node_modules/dist/.git) */
    @GetMapping
    public AjaxResult tree(@PathVariable Long appId)
    {
        AiApp app = requireOwner(appId);
        return AjaxResult.success(appFileService.tree(app));
    }

    /** 单个文件正文(文本 ≤200KB;二进制只给大小) */
    @GetMapping("/content")
    public AjaxResult content(@PathVariable Long appId, @RequestParam("path") String path)
    {
        if (path == null || path.isBlank())
        {
            throw new ServiceException("文件路径不能为空");
        }
        AiApp app = requireOwner(appId);
        Map<String, Object> data = appFileService.read(app, path.trim());
        return AjaxResult.success(data);
    }

    /** 归属人校验:应用必须存在,且当前登录用户是它的归属人 */
    private AiApp requireOwner(Long appId)
    {
        if (appId == null)
        {
            throw new ServiceException("应用 ID 不能为空");
        }
        AiApp app = aiAppService.selectAiAppById(appId);
        if (app == null)
        {
            throw new ServiceException("应用不存在或无权访问");
        }
        if (!getUserId().equals(app.getOwnerUserId()))
        {
            throw new ServiceException("只有应用归属人可以查看源码");
        }
        return app;
    }
}
