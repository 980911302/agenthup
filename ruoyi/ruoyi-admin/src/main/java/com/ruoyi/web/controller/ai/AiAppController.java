package com.ruoyi.web.controller.ai;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.system.service.IAiAppService;

/**
 * 应用 接口(平台前端 / 宿主使用)。
 *
 * <p>这里只做「打开应用」需要的控制面动作:签发应用数据访问上下文,由宿主转发给
 * iframe 里的应用(SDK 契约见 docs/应用模块.md)。应用的数据读写不经过本控制器,
 * 由数据面(PostgREST)直接承载。
 *
 * <p>鉴权:登录即可调用,属主校验在服务层(应用是个人数据,管理员不放行跨用户访问)。
 *
 * @author ruoyi
 */
@RestController
@RequestMapping("/ai/app")
public class AiAppController extends BaseController
{
    @Autowired
    private IAiAppService aiAppService;

    /** 取应用数据访问上下文(令牌/apiBase/profile),打开应用或预览时调用 */
    @PostMapping("/{appId}/token")
    public AjaxResult token(@PathVariable Long appId)
    {
        return success(aiAppService.issueDataContext(appId, getUserId()));
    }
}
