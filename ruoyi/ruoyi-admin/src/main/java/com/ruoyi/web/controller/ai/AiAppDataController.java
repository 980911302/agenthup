package com.ruoyi.web.controller.ai;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.ai.appdata.AppDataProperties;
import com.ruoyi.system.ai.appdata.AppDataService;
import com.ruoyi.system.ai.appdata.AppDataTable;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.service.IAiAppService;
import com.ruoyi.common.core.controller.BaseController;

/**
 * 应用数据表的**只读**浏览接口(预览面板「数据」页)。
 *
 * <p>数据面(浏览器直连 PostgREST)走的是应用自己的令牌;这里是**控制面**的另一条只读通道,
 * 给搭建者看「智能体到底建了哪些表、里面有什么」。所以:
 * <ul>
 *   <li><b>只读</b>:没有增删改,写数据仍然只能由应用本身(应用令牌)或智能体工具完成;</li>
 *   <li><b>仅归属人</b>:应用使用者看的是页面,不需要看原始表;把别人的表暴露给使用者
 *       等于绕过应用自己的权限设计;</li>
 *   <li>单页上限 {@link AppDataService#MAX_BROWSE_ROWS},不做全表导出。</li>
 * </ul>
 *
 * <p>表名走 {@code AppDataService} 的标识符白名单 + schema 限定,不接受原始 SQL。
 *
 * @author ruoyi
 */
@RestController
@RequestMapping("/ai/app/{appId}/data")
public class AiAppDataController extends BaseController
{
    @Autowired
    private IAiAppService aiAppService;

    @Autowired
    private AppDataService appDataService;

    @Autowired
    private AppDataProperties appDataProperties;

    /**
     * 表清单:表名、行数、列定义。
     *
     * <p>数据层没部署时返回 {@code enabled=false} + 空数组,而不是报错 —— 面板据此显示
     * 「当前环境没启用应用数据层」,比抛一个 500 更清楚。
     */
    @GetMapping("/tables")
    public AjaxResult tables(@PathVariable Long appId)
    {
        requireOwner(appId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", appDataProperties.isEnabled());
        if (!appDataProperties.isEnabled())
        {
            data.put("tables", List.of());
            data.put("message", "当前环境未启用应用数据层(ruoyi.ai.app-data.enabled=false)");
            return AjaxResult.success(data);
        }
        List<Map<String, Object>> tables = new ArrayList<>();
        for (AppDataTable table : appDataService.listTables(appId))
        {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", table.name());
            item.put("rowCount", appDataService.countRows(appId, table.name()));
            item.put("columns", table.columns());
            tables.add(item);
        }
        data.put("tables", tables);
        return AjaxResult.success(data);
    }

    /**
     * 一页行数据。
     *
     * @param limit  单页条数(默认 50,上限 200)
     * @param offset 偏移(默认 0)
     */
    @GetMapping("/tables/{table}/rows")
    public AjaxResult rows(@PathVariable Long appId, @PathVariable String table,
            @RequestParam(value = "limit", defaultValue = "50") int limit,
            @RequestParam(value = "offset", defaultValue = "0") int offset)
    {
        requireOwner(appId);
        if (!appDataProperties.isEnabled())
        {
            throw new ServiceException("当前环境未启用应用数据层");
        }
        // 只允许浏览真实存在的 BASE TABLE:白名单校验之外再确认它是这张 schema 里的表,
        // 避免把视图或别的对象当表查
        AppDataTable target = appDataService.listTables(appId).stream()
                .filter(item -> item.name().equals(table))
                .findFirst()
                .orElseThrow(() -> new ServiceException("数据表不存在: " + table));
        int safeLimit = Math.max(1, Math.min(limit, AppDataService.MAX_BROWSE_ROWS));
        int safeOffset = Math.max(0, offset);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("table", target.name());
        data.put("columns", target.columns());
        data.put("limit", safeLimit);
        data.put("offset", safeOffset);
        data.put("total", appDataService.countRows(appId, target.name()));
        data.put("rows", appDataService.selectRows(appId, target.name(), safeLimit, safeOffset));
        return AjaxResult.success(data);
    }

    /** 归属人校验:应用必须存在,且当前登录用户是它的归属人。 */
    private void requireOwner(Long appId)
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
            throw new ServiceException("只有应用归属人可以查看数据表");
        }
    }
}
