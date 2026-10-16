package com.ruoyi.system.tool;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.domain.AiAppPublish;
import com.ruoyi.system.service.IAiAppPublishService;
import com.ruoyi.system.service.IAiAppService;

/**
 * 应用工具(系统工具):定应用名、发布到公网域名。
 *
 * <p>与 {@link AppDataTools} 同一条红线:<b>应用ID 永远由服务端按当前会话推导</b>,
 * 不作为工具参数暴露 —— 模型只能作用在「当前会话/项目绑定的那个应用」上。
 *
 * <p>为什么应用名要单独一个工具:应用默认名取自会话标题(用户那句原话),做成站名很难看。
 * 模型在开工前跟用户对齐名称后写进来,「我的应用」与发布页显示的就是这个名字。
 *
 * <p>发布走 {@link IAiAppPublishService}:域名只填前缀,完整域名由平台拼固定后缀;
 * 中文域名、保留字、占用、配额都在服务层拒绝,工具只负责把规则讲清楚并把结果原样回给模型。
 *
 * @author ruoyi
 */
@Component
public class AppTools
{
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private IAiAppService aiAppService;

    @Autowired
    private IAiAppPublishService aiAppPublishService;

    @Tool(description = "给当前应用定名称(和可选描述),这是「我的应用」与发布页显示的站名。"
            + "开工前先跟用户对齐一次:问用户这个应用叫什么;用户说「你定」就自己取一个简短中文名(如「家庭记账」)。"
            + "应用由平台按当前会话自动创建,不需要也不能传应用ID;已存在的应用会改名。"
            + "不要用用户那句原话当站名。")
    public String appCreate(
            @ToolParam(description = "应用名称,简短中文名(如「家庭记账」「打卡小助手」),不超过 20 字") String name,
            @ToolParam(description = "一句话描述这个应用做什么(可选)", required = false) String description)
    {
        AiApp app = aiAppService.resolveForSession(WorkspaceContext.getOrNull(), operatorUserId(),
                OperatorContext.getUsername(), OperatorContext.isAdmin(), name, description);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", true);
        payload.put("appId", app.getAppId());
        payload.put("appName", app.getAppName());
        payload.put("description", app.getDescription());
        payload.put("hint", "应用名已确定。如需发布到公网,先问用户要用哪个域名前缀"
                + "(只能是英文小写字母、数字、连字符,不能用中文;可给一两个拼音/英文候选让用户挑),再调用 appPublish。");
        return toJson(payload);
    }

    @Tool(description = "把当前应用发布到公网域名,用户可以通过 https://{域名前缀}.<平台后缀>/ 访问。"
            + "前置条件:必须已经构建过(工作区执行 sh check.sh build 生成 app/dist),否则会报没有构建产物。"
            + "域名前缀必须由用户确认:只能是英文小写字母、数字和连字符,长度 3~40,不能用中文、不能带 http:// 或点号"
            + "(整段网址也可以,平台会自动剥掉协议与后缀)。用户没给域名就先问,不要自己擅自占用域名;"
            + "用户没主意时可给一两个基于应用名的拼音/英文候选。重复发布同一域名=覆盖线上内容。")
    public String appPublish(
            @ToolParam(description = "域名前缀,如 my-notes(英文小写字母/数字/连字符,不能用中文)") String domain)
    {
        AiApp app = currentApp();
        AiAppPublish record = aiAppPublishService.publish(app.getAppId(), operatorUserId(),
                OperatorContext.getUsername(), domain);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", true);
        payload.put("appId", record.getAppId());
        payload.put("domain", record.getDomain());
        payload.put("url", record.getEntryUrl());
        payload.put("appVersion", record.getAppVersion());
        payload.put("verifyStatus", record.getVerifyStatus());
        payload.put("message", record.getMessage());
        payload.put("hint", "把访问地址原样告诉用户。verifyStatus=OK 表示网关已能打开该站点;"
                + "FAILED 时把 message 一起说明(通常是网关泛域名站点/证书还没配好,或首页还没构建)。");
        return toJson(payload);
    }

    /** 解析当前应用:会话来自 WorkspaceContext,操作者来自 OperatorContext(工具调用线程上由框架绑定) */
    private AiApp currentApp()
    {
        String sessionId = WorkspaceContext.getOrNull();
        if (sessionId == null || sessionId.isBlank())
        {
            throw new ServiceException("当前不在会话上下文中,无法解析应用");
        }
        return aiAppService.resolveForSession(sessionId, operatorUserId(),
                OperatorContext.getUsername(), OperatorContext.isAdmin());
    }

    private Long operatorUserId()
    {
        Long userId = OperatorContext.getUserId();
        if (userId == null)
        {
            throw new ServiceException("无法确定当前操作者身份,拒绝操作应用");
        }
        return userId;
    }

    private String toJson(Object value)
    {
        try
        {
            return objectMapper.writeValueAsString(value);
        }
        catch (JsonProcessingException e)
        {
            throw new ServiceException("结果序列化失败: " + e.getMessage());
        }
    }
}
