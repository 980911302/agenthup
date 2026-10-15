package com.ruoyi.system.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import com.ruoyi.system.ai.appdata.AppDataColumn;
import com.ruoyi.system.ai.appdata.AppDataService;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.service.IAiAppService;
import com.ruoyi.system.tool.AppDataTools.AppDataColumnSpec;

/**
 * 应用数据工具的两个关键面:
 * ① 工具定义(名字与入参 schema)能被模型正确理解 —— 尤其建表的嵌套字段数组;
 * ② 应用ID 由会话上下文推导并透传给 AppDataService,而不是模型传参。
 */
class AppDataToolsTest
{
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final IAiAppService aiAppService = mock(IAiAppService.class);
    private final AppDataService appDataService = mock(AppDataService.class);
    private final AppDataTools tools = newTools();

    @AfterEach
    void tearDown()
    {
        WorkspaceContext.restore(null);
        OperatorContext.restore(null);
    }

    private AppDataTools newTools()
    {
        AppDataTools instance = new AppDataTools();
        ReflectionTestUtils.setField(instance, "aiAppService", aiAppService);
        ReflectionTestUtils.setField(instance, "appDataService", appDataService);
        return instance;
    }

    @Test
    void exposesTheFourToolsWithUsableSchemas() throws Exception
    {
        Map<String, ToolCallback> byName = Arrays.stream(MethodToolCallbackProvider.builder()
                        .toolObjects(tools).build().getToolCallbacks())
                .collect(Collectors.toMap(callback -> callback.getToolDefinition().name(), Function.identity()));

        assertTrue(byName.keySet().containsAll(List.of(
                "appDataListTables", "appDataCreateTable", "appDataAddColumn", "appDataDropTable")),
                "工具名应与 AGENTS.md 约定一致: " + byName.keySet());

        JsonNode schema = objectMapper.readTree(
                byName.get("appDataCreateTable").getToolDefinition().inputSchema());
        JsonNode columns = schema.path("properties").path("columns");
        assertEquals("array", columns.path("type").asText(), "columns 应为数组: " + schema);
        assertEquals("string", schema.path("properties").path("table").path("type").asText(),
                "table 应为字符串: " + schema);
        assertTrue(schema.path("required").toString().contains("table"), "table 必填: " + schema);
        // 嵌套字段定义(record)必须展开成对象属性,否则模型不知道每列该传什么
        assertEquals("string", nestedProperty(schema, "name").asText(), "字段应有 name: " + schema);
        assertEquals("string", nestedProperty(schema, "type").asText(), "字段应有 type: " + schema);
    }

    /** 取 columns 数组元素里的某个属性类型名(兼容 $ref/definitions 展开前的结构差异,取第一个能命中的) */
    private JsonNode nestedProperty(JsonNode schema, String property)
    {
        JsonNode items = schema.path("properties").path("columns").path("items");
        if (items.path("properties").has(property))
        {
            return items.path("properties").path(property).path("type");
        }
        String ref = items.path("$ref").asText("");
        if (!ref.isEmpty())
        {
            JsonNode target = schema.path("definitions").path(ref.substring(ref.lastIndexOf('/') + 1));
            return target.path("properties").path(property).path("type");
        }
        return items;
    }

    @Test
    void createTableResolvesAppFromSessionAndForwardsColumns()
    {
        bindContext();
        when(aiAppService.resolveForSession("s1", 3L, "alice", false)).thenReturn(app(7L));

        String result = tools.appDataCreateTable("notes",
                List.of(new AppDataColumnSpec("content", "text", null, null)));

        verify(appDataService).createTable(7L, "notes",
                List.of(new AppDataColumn("content", "text", true, null)));
        assertTrue(result.contains("\"appId\":7"), result);
    }

    @Test
    void listTablesUsesResolvedAppId()
    {
        bindContext();
        when(aiAppService.resolveForSession("s1", 3L, "alice", false)).thenReturn(app(7L));
        when(appDataService.listTables(7L)).thenReturn(List.of());

        assertEquals("[]", tools.appDataListTables());
        verify(appDataService).listTables(7L);
    }

    @Test
    void rejectsWhenNoSessionBound()
    {
        assertThrows(ServiceException.class, () -> tools.appDataDropTable("notes"));
    }

    private void bindContext()
    {
        WorkspaceContext.bind("s1");
        OperatorContext.bind("alice", 3L, false);
    }

    private static AiApp app(Long appId)
    {
        AiApp app = new AiApp();
        app.setAppId(appId);
        return app;
    }
}
