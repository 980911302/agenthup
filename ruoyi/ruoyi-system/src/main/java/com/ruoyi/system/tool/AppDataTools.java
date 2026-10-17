package com.ruoyi.system.tool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.ai.appdata.AppDataColumn;
import com.ruoyi.system.ai.appdata.AppDataService;
import com.ruoyi.system.domain.AiApp;
import com.ruoyi.system.service.IAiAppService;

/**
 * 应用数据工具(系统工具)。
 *
 * <p>让搭建智能体在对话中为「应用」建表、加列、删表、看表结构 —— 等价于 baize 那边的
 * MCP 建表工具,只是走本平台的系统工具通道({@code @Tool} bean → ai_tool 同步 →
 * 在智能体上勾选后生效)。
 *
 * <p><b>应用ID 一律由服务端按当前会话推导,绝不作为 {@code @ToolParam} 暴露</b>
 * (与 AiJobTools 的 owner/agentId 同一条红线):模型只能操作"当前会话/项目绑定的那个应用"。
 * 首次使用时应用不存在会自动创建并绑定(见 {@link IAiAppService#resolveForSession})。
 *
 * <p>具体 DDL 执行与白名单校验在 {@link AppDataService};工作区路径、数据空间隔离
 * 见 docs/应用模块.md。
 *
 * @author ruoyi
 */
@Component
public class AppDataTools
{
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private IAiAppService aiAppService;

    @Autowired
    private AppDataService appDataService;

    @Tool(description = "列出当前应用的数据表与字段。应用由平台按当前会话自动解析:"
            + "已绑定就直接用,未绑定会用默认模版初始化应用(脚手架写入工作区 app/ 目录)。"
            + "不需要也不能传应用ID。")
    public String appDataListTables()
    {
        AiApp app = currentApp();
        return toJson(appDataService.listTables(app.getAppId()));
    }

    @Tool(description = "为当前应用创建数据表。平台自动补 id(自增主键)与 created_at(创建时间)两个字段,"
            + "不要在 columns 里重复声明。字段类型白名单:text/int/bigint/numeric/bool/timestamptz/jsonb/uuid/date;"
            + "表名与字段名以小写字母开头,仅小写字母/数字/下划线。建表前可先用 appDataListTables 看现状。")
    public String appDataCreateTable(
            @ToolParam(description = "表名,如 orders") String table,
            @ToolParam(description = "字段列表;每项含 name/type,可选 nullable(默认 true)与 defaultValue。defaultValue **只支持** now() / gen_random_uuid() / 数字 / true / false —— 字符串字面量(如 portrait、new)会被拒绝,需要固定初始值时请写进插入语句或由页面兜底") List<AppDataColumnSpec> columns)
    {
        AiApp app = currentApp();
        appDataService.createTable(app.getAppId(), table, toColumns(columns));
        return result(app, table);
    }

    @Tool(description = "为当前应用的已有表添加字段。不能改列名或删列(删列/删表用 appDataDropTable 或新建表迁移);"
            + "类型白名单与命名规则同建表。")
    public String appDataAddColumn(
            @ToolParam(description = "表名") String table,
            @ToolParam(description = "字段名,小写字母开头,仅小写字母/数字/下划线") String name,
            @ToolParam(description = "字段类型:text/int/bigint/numeric/bool/timestamptz/jsonb/uuid/date") String type,
            @ToolParam(description = "是否可空,默认 true", required = false) Boolean nullable,
            @ToolParam(description = "默认值,仅支持 now()/gen_random_uuid()/数字/true/false(可选)", required = false) String defaultValue)
    {
        AiApp app = currentApp();
        appDataService.addColumn(app.getAppId(), table,
                new AppDataColumn(name, type, nullable == null || nullable, defaultValue));
        return result(app, table);
    }

    @Tool(description = "删除当前应用的整张表及其数据(不可恢复)。调用前必须先向用户确认表名与影响。")
    public String appDataDropTable(@ToolParam(description = "要删除的表名") String table)
    {
        AiApp app = currentApp();
        appDataService.dropTable(app.getAppId(), table);
        return result(app, table);
    }

    /** 建表字段定义(工具入参)。nullable 缺省视为可空;类型与默认值白名单由服务端校验。 */
    public record AppDataColumnSpec(String name, String type, Boolean nullable, String defaultValue)
    {
    }

    private List<AppDataColumn> toColumns(List<AppDataColumnSpec> specs)
    {
        if (specs == null || specs.isEmpty())
        {
            throw new ServiceException("建表至少要有一个字段");
        }
        return specs.stream()
                .map(spec -> new AppDataColumn(spec.name(), spec.type(),
                        spec.nullable() == null || spec.nullable(), spec.defaultValue()))
                .toList();
    }

    /** 解析当前应用:会话来自 WorkspaceContext,操作者来自 OperatorContext(都在工具调用线程上由框架绑定)。 */
    private AiApp currentApp()
    {
        String sessionId = WorkspaceContext.getOrNull();
        if (sessionId == null || sessionId.isBlank())
        {
            throw new ServiceException("当前不在会话上下文中,无法解析应用");
        }
        Long userId = OperatorContext.getUserId();
        if (userId == null)
        {
            throw new ServiceException("无法确定当前操作者身份,拒绝操作应用数据");
        }
        return aiAppService.resolveForSession(sessionId, userId,
                OperatorContext.getUsername(), OperatorContext.isAdmin());
    }

    private String result(AiApp app, String table)
    {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", true);
        payload.put("appId", app.getAppId());
        payload.put("table", table);
        return toJson(payload);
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
