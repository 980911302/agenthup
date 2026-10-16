package com.ruoyi.system.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.test.util.ReflectionTestUtils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.domain.AiAppPublish;
import com.ruoyi.system.service.IAiAppPublishService;
import com.ruoyi.system.service.IAiAppService;

/**
 * 应用工具(appCreate/appPublish):工具名与入参 schema 能被模型正确理解,
 * 且应用ID 一律由会话上下文推导 —— 模型没有、也不该有 appId 参数。
 */
class AppToolsTest
{
    private final ObjectMapper objectMapper = new ObjectMapper();

    private final IAiAppService aiAppService = mock(IAiAppService.class);

    private final IAiAppPublishService publishService = mock(IAiAppPublishService.class);

    private final AppTools tools = newTools();

    @AfterEach
    void tearDown()
    {
        WorkspaceContext.restore(null);
        OperatorContext.restore(null);
    }

    private AppTools newTools()
    {
        AppTools instance = new AppTools();
        ReflectionTestUtils.setField(instance, "aiAppService", aiAppService);
        ReflectionTestUtils.setField(instance, "aiAppPublishService", publishService);
        return instance;
    }

    @Test
    void exposesAppCreateAndAppPublishWithoutAppIdParameter() throws Exception
    {
        Map<String, ToolCallback> byName = Arrays.stream(MethodToolCallbackProvider.builder()
                        .toolObjects(tools).build().getToolCallbacks())
                .collect(Collectors.toMap(callback -> callback.getToolDefinition().name(), Function.identity()));

        assertTrue(byName.keySet().containsAll(List.of("appCreate", "appPublish")), byName.keySet().toString());

        JsonNode publish = objectMapper.readTree(byName.get("appPublish").getToolDefinition().inputSchema());
        assertFalse(publish.path("properties").has("appId"), "appId 绝不能是模型入参: " + publish);
        assertEquals("string", publish.path("properties").path("domain").path("type").asText(), publish.toString());
        assertTrue(publish.path("required").toString().contains("domain"), "domain 必填: " + publish);

        JsonNode create = objectMapper.readTree(byName.get("appCreate").getToolDefinition().inputSchema());
        assertFalse(create.path("properties").has("appId"), "appId 绝不能是模型入参: " + create);
        assertTrue(create.path("required").toString().contains("name"), "name 必填: " + create);
        assertEquals("string", create.path("properties").path("description").path("type").asText(), create.toString());
    }

    @Test
    void appCreateForwardsNameAndDescriptionToResolve()
    {
        bindContext();
        AiApp app = app(7L, "家庭记账", "记录每天开支");
        when(aiAppService.resolveForSession("s1", 3L, "alice", false, "家庭记账", "记录每天开支")).thenReturn(app);

        String result = tools.appCreate("家庭记账", "记录每天开支");

        verify(aiAppService).resolveForSession("s1", 3L, "alice", false, "家庭记账", "记录每天开支");
        assertTrue(result.contains("家庭记账"), result);
        assertTrue(result.contains("appPublish"), "应提示下一步怎么发布: " + result);
    }

    @Test
    void appPublishResolvesAppFromSessionAndReturnsUrl()
    {
        bindContext();
        when(aiAppService.resolveForSession("s1", 3L, "alice", false)).thenReturn(app(7L, "家庭记账", null));
        AiAppPublish record = new AiAppPublish();
        record.setAppId(7L);
        record.setDomain("family-books.zhanglinlin.top");
        record.setEntryUrl("https://family-books.zhanglinlin.top/");
        record.setVerifyStatus("OK");
        when(publishService.publish(7L, 3L, "alice", "family-books")).thenReturn(record);

        String result = tools.appPublish("family-books");

        assertTrue(result.contains("https://family-books.zhanglinlin.top/"), result);
        assertTrue(result.contains("\"verifyStatus\":\"OK\""), result);
    }

    @Test
    void toolsRejectWhenNoSessionBound()
    {
        assertThrows(ServiceException.class, () -> tools.appPublish("my-notes"));
        assertThrows(ServiceException.class, () -> tools.appCreate("某应用", null));
    }

    private void bindContext()
    {
        WorkspaceContext.bind("s1");
        OperatorContext.bind("alice", 3L, false);
    }

    private static AiApp app(Long appId, String name, String description)
    {
        AiApp app = new AiApp();
        app.setAppId(appId);
        app.setAppName(name);
        app.setDescription(description);
        return app;
    }
}
