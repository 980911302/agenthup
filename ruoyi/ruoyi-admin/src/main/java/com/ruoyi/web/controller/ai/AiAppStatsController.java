package com.ruoyi.web.controller.ai;

import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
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
import com.ruoyi.system.ai.app.AppRequestStatService;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.mapper.AiLlmCallMapper;
import com.ruoyi.system.service.IAiAppService;

/**
 * 应用「更多 → 分析」的数据面(只读,仅归属人)。
 *
 * <p>两块口径:
 * <ul>
 *   <li><b>访问</b>:{@link AppRequestStatService} 在页面请求经过后端时按天累加(Redis),
 *       这里只做读取。公网发布页与预览页都在内,数据面(PostgREST)调用不算;</li>
 *   <li><b>助手用量</b>:{@code ai_llm_call} 按该应用的 runtime agent 聚合 —— 这是**已有**的
 *       计量数据,不额外采集。使用者越多、问得越多,这里的调用次数与 token 越大。</li>
 * </ul>
 *
 * <p>只给归属人看:使用者看的是应用本身,不需要知道别人用了多少。
 *
 * @author ruoyi
 */
@RestController
@RequestMapping("/ai/app/{appId}/stats")
public class AiAppStatsController extends BaseController
{
    @Autowired
    private IAiAppService aiAppService;

    @Autowired
    private AppRequestStatService appRequestStatService;

    @Autowired
    private AiLlmCallMapper aiLlmCallMapper;

    /**
     * @param days 访问统计的窗口天数(1~30,默认 7)
     * @param usageDays 助手用量的窗口天数(默认 30)
     */
    @GetMapping
    public AjaxResult stats(@PathVariable Long appId,
            @RequestParam(value = "days", defaultValue = "7") int days,
            @RequestParam(value = "usageDays", defaultValue = "30") int usageDays)
    {
        AiApp app = requireOwner(appId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("visits", appRequestStatService.snapshot(appId, days));
        data.put("assistant", assistantUsage(app, usageDays));
        return AjaxResult.success(data);
    }

    /** 助手用量:按 runtime agent 聚合 LLM 调用(跨所有使用者,归属人视角的总量) */
    private Map<String, Object> assistantUsage(AiApp app, int usageDays)
    {
        Map<String, Object> usage = new LinkedHashMap<>();
        Long agentId = app.getRuntimeAgentId();
        usage.put("agentId", agentId);
        usage.put("enabled", agentId != null);
        int safeDays = Math.max(1, Math.min(usageDays, 90));
        usage.put("range", safeDays);
        if (agentId == null)
        {
            usage.put("calls", 0L);
            usage.put("tokens", 0L);
            return usage;
        }
        Calendar calendar = Calendar.getInstance();
        calendar.add(Calendar.DAY_OF_MONTH, -safeDays);
        Date since = calendar.getTime();
        long calls = 0L;
        long tokens = 0L;
        String agentName = null;
        List<Map<String, Object>> rows = aiLlmCallMapper.selectByAgent(since, 200);
        for (Map<String, Object> row : rows)
        {
            Object id = row.get("agentId");
            if (id == null || !agentId.equals(Long.valueOf(String.valueOf(id))))
            {
                continue;
            }
            calls += toLong(row.get("callCount"));
            tokens += toLong(row.get("totalTokens"));
            Object name = row.get("agentName");
            agentName = name == null ? null : String.valueOf(name);
            break;
        }
        usage.put("calls", calls);
        usage.put("tokens", tokens);
        usage.put("agentName", agentName);
        return usage;
    }

    private long toLong(Object value)
    {
        if (value == null)
        {
            return 0L;
        }
        if (value instanceof Number number)
        {
            return number.longValue();
        }
        try
        {
            return Long.parseLong(String.valueOf(value));
        }
        catch (NumberFormatException e)
        {
            return 0L;
        }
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
            throw new ServiceException("只有应用归属人可以查看统计");
        }
        return app;
    }
}
