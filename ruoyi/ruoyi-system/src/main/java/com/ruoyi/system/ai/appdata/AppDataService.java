package com.ruoyi.system.ai.appdata;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.common.exception.ServiceException;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;

/**
 * 应用数据层控制面。
 *
 * <p>数据面(浏览器 → nginx → PostgREST → Postgres)不经过本服务;本服务只做控制面三件事:
 * <ul>
 *   <li><b>供给/回收</b>:每个应用一个 {@code app_{appId}} schema 与 {@code app_{appId}_owner} 角色,
 *       供给 SQL 模板与隔离模型见 docs/应用数据层设计.md §4;</li>
 *   <li><b>受限 DDL</b>:标识符/类型/默认值全部走白名单,不接受原始 SQL
 *       (建表自动补 {@code id} 自增主键与 {@code created_at});</li>
 *   <li><b>令牌</b>:HS256,claims {@code role/app/sub/mode},与 PostgREST 的
 *       APP_DATA_JWT_SECRET 同密钥(见 deploy/supabase/)。</li>
 * </ul>
 *
 * <p><b>本服务不做权限校验</b>(平台侧还没有应用实体):调用方必须先确认「该用户可操作该应用」,
 * 再调用建表或签发令牌。
 *
 * <p>控制面是低频操作,直接用 {@link DriverManager} 开短连接,不引入连接池;
 * 每个操作在一个事务内完成,并用 advisory lock 按应用串行化(防并发供给/DDL 互踩)。
 *
 * @author ruoyi
 */
@Service
public class AppDataService
{
    private static final Logger log = LoggerFactory.getLogger(AppDataService.class);

    /** schema 前缀,与 deploy/supabase/init/98-platform.sql 的 pre_config 正则 {@code ^app_[0-9]+$} 对应 */
    static final String SCHEMA_PREFIX = "app_";

    /** 应用角色后缀 */
    static final String ROLE_SUFFIX = "_owner";

    /**
     * 公开只读角色后缀。
     *
     * <p>给「已发布到公网的站点」用:只 grant select,拿不到 insert/update/delete。
     * 令牌**不下发到页面** —— 公网页请求同源的 {@code /app-data/**},平台在服务端
     * 用这个角色的短时令牌代打 PostgREST(见 AppPublicDataProxy),
     * 所以 PostgREST 不必公网暴露,页面也拿不到任何可写的凭证。
     */
    static final String READER_SUFFIX = "_reader";

    /** PostgREST 的连接角色,供给时把应用角色授予它(deploy/supabase/docker-compose.yml) */
    static final String AUTHENTICATOR_ROLE = "authenticator";

    /** 标识符白名单:小写字母开头,仅小写字母/数字/下划线,最长 63(Postgres 标识符上限) */
    private static final Pattern IDENTIFIER_PATTERN = Pattern.compile("[a-z][a-z0-9_]{0,62}");

    private static final Pattern NUMERIC_DEFAULT_PATTERN = Pattern.compile("-?\\d+(\\.\\d+)?");

    /** 允许的默认值表达式(统一小写比较;不接受任意 SQL 函数/字面量,防注入) */
    private static final Set<String> EXPRESSION_DEFAULTS = Set.of("now()", "gen_random_uuid()");

    /** 令牌用途(与平台「预览/发布」语义对齐) */
    private static final Set<String> TOKEN_MODES = Set.of("preview", "release");

    /** HS256 密钥最小长度,短于此 PostgREST 会拒收签名 */
    private static final int MIN_JWT_SECRET_LENGTH = 32;

    private static final int LOGIN_TIMEOUT_SECONDS = 5;

    /** 数据浏览单页上限:面板一次只渲染几十行,再大既没人看也拖慢页面 */
    public static final int MAX_BROWSE_ROWS = 200;

    /** 行数据按 JSON 取回(to_jsonb 统一时间/jsonb/numeric 的序列化,不用逐类型判) */
    private static final ObjectMapper ROW_JSON = new ObjectMapper();

    private static final TypeReference<LinkedHashMap<String, Object>> ROW_TYPE =
            new TypeReference<LinkedHashMap<String, Object>>()
            {
            };

    /** 对外类型语义名 → Postgres 类型 */
    private static final Map<String, String> COLUMN_TYPES = Map.ofEntries(
            Map.entry("text", "text"),
            Map.entry("int", "integer"),
            Map.entry("bigint", "bigint"),
            Map.entry("numeric", "numeric"),
            Map.entry("bool", "boolean"),
            Map.entry("timestamptz", "timestamptz"),
            Map.entry("jsonb", "jsonb"),
            Map.entry("uuid", "uuid"),
            Map.entry("date", "date"));

    private final AppDataProperties properties;

    public AppDataService(AppDataProperties properties)
    {
        this.properties = properties;
    }

    // ==================== 供给 / 回收 ====================

    /**
     * 供给应用数据空间:确保 {@code app_{appId}} schema 与 {@code app_{appId}_owner} 角色存在并授权。
     *
     * <p>幂等,可重复调用(补授权/修复误删);执行完通知 PostgREST 重载配置与 schema 缓存。
     */
    public void provision(long appId)
    {
        executeStatements(provisionStatements(appId));
        log.info("app-data provisioned: appId={}", appId);
    }

    /**
     * 回收应用数据空间:drop schema(含其中的表)并删除应用角色。
     *
     * <p>删除应用时调用;幂等,重复调用不报错。
     */
    public void dropAppData(long appId)
    {
        executeStatements(dropStatements(appId));
        log.info("app-data dropped: appId={}", appId);
    }

    /** 供给语句(包级可见,便于测试断言);调用方自行保证顺序执行。 */
    List<String> provisionStatements(long appId)
    {
        requireAppId(appId);
        String schema = quote(schemaName(appId));
        String role = quote(roleName(appId));
        String rawRole = roleName(appId);
        List<String> statements = withLock(appId);
        statements.add("create schema if not exists " + schema);
        // CREATE ROLE 没有 IF NOT EXISTS,DO 块里先查 pg_roles;plpgsql 里 DDL 必须走 EXECUTE
        statements.add("do $$ begin if not exists (select from pg_roles where rolname = '" + rawRole
                + "') then execute 'create role " + rawRole + " nologin'; end if; end; $$");
        statements.add("grant usage on schema " + schema + " to " + role);
        statements.add("grant all on all tables in schema " + schema + " to " + role);
        statements.add("grant all on all sequences in schema " + schema + " to " + role);
        // 默认权限:之后由本连接用户创建的表/序列自动带上授权(表归供给角色所有,RLS 才能约束应用角色)
        statements.add("alter default privileges in schema " + schema + " grant all on tables to " + role);
        statements.add("alter default privileges in schema " + schema + " grant all on sequences to " + role);
        statements.add("grant " + role + " to " + quote(AUTHENTICATOR_ROLE));
        statements.addAll(publicReaderGrants(appId));
        statements.addAll(reloadNotifications());
        return statements;
    }

    /**
     * 公开只读角色的建角色 + 授权语句(不含 advisory lock 与 reload,便于被供给语句内联)。
     *
     * <p>只 {@code grant select}:公网站点能看,不能改。序列不授权 —— 只读用不上,
     * 给了反而让「只读」这件事在权限表上不再一眼可证。
     */
    private List<String> publicReaderGrants(long appId)
    {
        String schema = quote(schemaName(appId));
        String rawReader = readerRoleName(appId);
        String reader = quote(rawReader);
        List<String> statements = new ArrayList<>();
        statements.add("do $$ begin if not exists (select from pg_roles where rolname = '" + rawReader
                + "') then execute 'create role " + rawReader + " nologin'; end if; end; $$");
        statements.add("grant usage on schema " + schema + " to " + reader);
        statements.add("grant select on all tables in schema " + schema + " to " + reader);
        statements.add("alter default privileges in schema " + schema + " grant select on tables to " + reader);
        statements.add("grant " + reader + " to " + quote(AUTHENTICATOR_ROLE));
        return statements;
    }

    /**
     * 给**存量**应用补建公开只读角色。
     *
     * <p>幂等。2026-10-19 之前供给的应用没有 reader 角色,发布时补一刀,
     * 不必让用户重建应用。
     */
    public void ensurePublicReader(long appId)
    {
        requireEnabled();
        requireAppId(appId);
        List<String> statements = withLock(appId);
        statements.addAll(publicReaderGrants(appId));
        statements.addAll(reloadNotifications());
        executeStatements(statements);
    }

    /** 回收语句(包级可见,便于测试断言)。 */
    List<String> dropStatements(long appId)
    {
        requireAppId(appId);
        String rawRole = roleName(appId);
        List<String> statements = withLock(appId);
        String rawReader = readerRoleName(appId);
        statements.add("drop schema if exists " + quote(schemaName(appId)) + " cascade");
        // 先撤销成员关系再删角色,否则仍被 authenticator 引用会删除失败
        statements.add("do $$ begin if exists (select from pg_roles where rolname = '" + rawRole
                + "') then execute 'revoke " + rawRole + " from " + AUTHENTICATOR_ROLE
                + "'; execute 'drop role " + rawRole + "'; end if; end; $$");
        statements.add("do $$ begin if exists (select from pg_roles where rolname = '" + rawReader
                + "') then execute 'revoke " + rawReader + " from " + AUTHENTICATOR_ROLE
                + "'; execute 'drop role " + rawReader + "'; end if; end; $$");
        statements.addAll(reloadNotifications());
        return statements;
    }

    // ==================== 受限 DDL ====================

    /**
     * 建表。列定义走白名单校验;未显式声明 {@code id} / {@code created_at} 时自动补齐
     * ({@code id bigint generated always as identity primary key}、{@code created_at timestamptz not null default now()})。
     */
    public void createTable(long appId, String table, List<AppDataColumn> columns)
    {
        String sql = createTableSql(appId, table, columns);
        executeStatements(withLockThen(appId, sql));
        log.info("app-data table created: appId={} table={}", appId, table);
    }

    /** 加列(类型/默认值同样走白名单)。 */
    public void addColumn(long appId, String table, AppDataColumn column)
    {
        validateIdentifier(table, "表名");
        String sql = "alter table " + qualified(appId, table) + " add column " + columnDefinition(column);
        executeStatements(withLockThen(appId, sql));
    }

    /** 删表(调用方应经用户确认后执行)。 */
    public void dropTable(long appId, String table)
    {
        validateIdentifier(table, "表名");
        executeStatements(withLockThen(appId, "drop table if exists " + qualified(appId, table)));
    }

    /** 列出应用数据空间里的表与列(读 information_schema,不加锁)。 */
    public List<AppDataTable> listTables(long appId)
    {
        requireEnabled();
        requireAppId(appId);
        String schema = schemaName(appId);
        Map<String, List<AppDataTable.AppDataTableColumn>> byTable = new LinkedHashMap<>();
        String tablesSql = "select table_name from information_schema.tables "
                + "where table_schema = ? and table_type = 'BASE TABLE' order by table_name";
        String columnsSql = "select table_name, column_name, data_type, is_nullable, column_default "
                + "from information_schema.columns where table_schema = ? order by table_name, ordinal_position";
        try (Connection connection = openConnection())
        {
            try (PreparedStatement statement = connection.prepareStatement(tablesSql))
            {
                statement.setString(1, schema);
                try (ResultSet rs = statement.executeQuery())
                {
                    while (rs.next())
                    {
                        byTable.put(rs.getString(1), new ArrayList<>());
                    }
                }
            }
            try (PreparedStatement statement = connection.prepareStatement(columnsSql))
            {
                statement.setString(1, schema);
                try (ResultSet rs = statement.executeQuery())
                {
                    while (rs.next())
                    {
                        byTable.computeIfAbsent(rs.getString(1), key -> new ArrayList<>())
                                .add(new AppDataTable.AppDataTableColumn(rs.getString(2), rs.getString(3),
                                        "YES".equalsIgnoreCase(rs.getString(4)), rs.getString(5)));
                    }
                }
            }
        }
        catch (SQLException e)
        {
            throw new ServiceException("应用数据层查询失败: " + e.getMessage());
        }
        List<AppDataTable> tables = new ArrayList<>();
        byTable.forEach((name, columns) -> tables.add(new AppDataTable(name, columns)));
        return tables;
    }

    /**
     * 读一页行数据(只读,供预览面板的「数据」页浏览)。
     *
     * <p>走 {@code to_jsonb(t)} 而不是逐列取值:时间戳 / jsonb / numeric / 数组都由 PG 统一
     * 序列化成 JSON,前端拿到的就是能直接渲染的结构,不用在这里枚举类型。
     *
     * <p>排序:有 {@code id} 列时按 id 倒序(后建的在后,浏览时最新的在最上面);
     * 没有就退回 {@code created_at}(建表时自动补),都没有则不排序。
     */
    public List<Map<String, Object>> selectRows(long appId, String table, int limit, int offset)
    {
        requireEnabled();
        String from = qualified(appId, table);
        int safeLimit = Math.max(1, Math.min(limit <= 0 ? 50 : limit, MAX_BROWSE_ROWS));
        int safeOffset = Math.max(0, offset);
        String order = rowOrderBy(appId, table);
        String sql = "select to_jsonb(t)::text from (select * from " + from
                + (order.isEmpty() ? "" : " order by " + order)
                + " limit " + safeLimit + " offset " + safeOffset + ") t";
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection connection = openConnection();
                PreparedStatement statement = connection.prepareStatement(sql);
                ResultSet rs = statement.executeQuery())
        {
            while (rs.next())
            {
                String json = rs.getString(1);
                if (json == null)
                {
                    continue;
                }
                try
                {
                    rows.add(ROW_JSON.readValue(json, ROW_TYPE));
                }
                catch (com.fasterxml.jackson.core.JsonProcessingException e)
                {
                    throw new ServiceException("行数据解析失败: " + e.getOriginalMessage());
                }
            }
        }
        catch (SQLException e)
        {
            throw new ServiceException("应用数据层查询失败: " + e.getMessage());
        }
        return rows;
    }

    /** 表的总行数(数据页显示「共 N 行」)。 */
    public long countRows(long appId, String table)
    {
        requireEnabled();
        String sql = "select count(*) from " + qualified(appId, table);
        try (Connection connection = openConnection();
                PreparedStatement statement = connection.prepareStatement(sql);
                ResultSet rs = statement.executeQuery())
        {
            return rs.next() ? rs.getLong(1) : 0L;
        }
        catch (SQLException e)
        {
            throw new ServiceException("应用数据层查询失败: " + e.getMessage());
        }
    }

    /** 浏览时的默认排序:优先 id(自增,顺序稳定),其次 created_at。 */
    private String rowOrderBy(long appId, String table)
    {
        Set<String> columns = new HashSet<>();
        String sql = "select column_name from information_schema.columns where table_schema = ? and table_name = ?";
        try (Connection connection = openConnection();
                PreparedStatement statement = connection.prepareStatement(sql))
        {
            statement.setString(1, schemaName(appId));
            statement.setString(2, table);
            try (ResultSet rs = statement.executeQuery())
            {
                while (rs.next())
                {
                    columns.add(rs.getString(1));
                }
            }
        }
        catch (SQLException e)
        {
            throw new ServiceException("应用数据层查询失败: " + e.getMessage());
        }
        if (columns.contains("id"))
        {
            return quote("id") + " desc";
        }
        if (columns.contains("created_at"))
        {
            return quote("created_at") + " desc";
        }
        return "";
    }

    /** 建表 DDL(包级可见,便于测试断言)。 */
    String createTableSql(long appId, String table, List<AppDataColumn> columns)
    {
        validateIdentifier(table, "表名");
        if (columns == null || columns.isEmpty())
        {
            throw new ServiceException("建表至少要有一个字段");
        }
        Set<String> names = new HashSet<>();
        for (AppDataColumn column : columns)
        {
            validateIdentifier(column.name(), "字段名");
            if (!names.add(column.name()))
            {
                throw new ServiceException("字段名重复: " + column.name());
            }
        }
        List<String> definitions = new ArrayList<>();
        if (!names.contains("id"))
        {
            definitions.add("\"id\" bigint generated always as identity primary key");
        }
        for (AppDataColumn column : columns)
        {
            definitions.add(columnDefinition(column));
        }
        if (!names.contains("created_at"))
        {
            definitions.add("\"created_at\" timestamptz not null default now()");
        }
        return "create table " + qualified(appId, table) + " (\n  "
                + String.join(",\n  ", definitions) + "\n)";
    }

    // ==================== 令牌 ====================

    /**
     * 签发应用令牌(HS256)。
     *
     * <p>claims: {@code role=app_{appId}_owner}(PostgREST 据此切角色)、
     * {@code app}/{@code sub}(审计与 RLS 策略)、可选 {@code mode}(preview/release)。
     * 权限校验由调用方完成 —— 本方法只保证「令牌只对这一个应用的数据空间有效」。
     */
    public AppDataToken mintToken(long appId, long userId, String mode)
    {
        requireEnabled();
        requireAppId(appId);
        if (userId <= 0)
        {
            throw new ServiceException("用户 ID 不合法: " + userId);
        }
        String normalizedMode = mode == null || mode.isBlank() ? null : mode.trim().toLowerCase(Locale.ROOT);
        if (normalizedMode != null && !TOKEN_MODES.contains(normalizedMode))
        {
            throw new ServiceException("令牌用途只支持 preview/release,收到: " + mode);
        }
        Date issuedAt = new Date();
        Date expiresAt = new Date(issuedAt.getTime() + properties.getTokenTtlSeconds() * 1000L);
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("role", roleName(appId));
        claims.put("app", String.valueOf(appId));
        claims.put("sub", String.valueOf(userId));
        if (normalizedMode != null)
        {
            claims.put("mode", normalizedMode);
        }
        String token = Jwts.builder()
                .setClaims(claims)
                .setIssuedAt(issuedAt)
                .setExpiration(expiresAt)
                .signWith(SignatureAlgorithm.HS256, jwtSecretBytes())
                .compact();
        return new AppDataToken(token, expiresAt.getTime() / 1000L);
    }

    /**
     * 签发**公开只读**令牌(HS256,role={@code app_{appId}_reader})。
     *
     * <p>只给 {@link AppPublicDataProxy} 在服务端代打 PostgREST 用,<b>绝不下发到页面</b>。
     * 因此有效期取极短的 {@code publicReadTokenTtlSeconds}(默认 120 秒) ——
     * 每次代理请求现签一枚,即使日志里漏出来也很快失效。
     *
     * <p>{@code sub} 固定为 {@code public}:公网访问没有平台身份,写成某个 userId
     * 会让审计日志里出现「这个人干的」这种假事实。
     */
    public AppDataToken mintPublicReadToken(long appId)
    {
        requireEnabled();
        requireAppId(appId);
        Date issuedAt = new Date();
        Date expiresAt = new Date(issuedAt.getTime() + properties.getPublicReadTokenTtlSeconds() * 1000L);
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("role", readerRoleName(appId));
        claims.put("app", String.valueOf(appId));
        claims.put("sub", "public");
        claims.put("mode", "public");
        String token = Jwts.builder()
                .setClaims(claims)
                .setIssuedAt(issuedAt)
                .setExpiration(expiresAt)
                .signWith(SignatureAlgorithm.HS256, jwtSecretBytes())
                .compact();
        return new AppDataToken(token, expiresAt.getTime() / 1000L);
    }

    // ==================== 内部 ====================

    /** 应用的 schema 名(应用侧请求头 Content-Profile/Accept-Profile 的值;pre_config 按此正则暴露) */
    public static String schemaName(long appId)
    {
        return SCHEMA_PREFIX + appId;
    }

    static String roleName(long appId)
    {
        return schemaName(appId) + ROLE_SUFFIX;
    }

    /** 应用的公开只读角色名 */
    static String readerRoleName(long appId)
    {
        return schemaName(appId) + READER_SUFFIX;
    }

    private static List<String> reloadNotifications()
    {
        List<String> statements = new ArrayList<>();
        statements.add("notify pgrst, 'reload config'");
        statements.add("notify pgrst, 'reload schema'");
        return statements;
    }

    private List<String> withLock(long appId)
    {
        requireAppId(appId);
        List<String> statements = new ArrayList<>();
        statements.add("select pg_advisory_xact_lock(hashtextextended('app-data:" + appId + "', 0))");
        return statements;
    }

    private List<String> withLockThen(long appId, String sql)
    {
        List<String> statements = withLock(appId);
        statements.add(sql);
        return statements;
    }

    private String columnDefinition(AppDataColumn column)
    {
        validateIdentifier(column.name(), "字段名");
        StringBuilder sql = new StringBuilder(quote(column.name())).append(' ').append(sqlType(column.type()));
        if (!column.nullable())
        {
            sql.append(" not null");
        }
        String defaultValue = defaultValueSql(column.defaultValue());
        if (defaultValue != null)
        {
            sql.append(" default ").append(defaultValue);
        }
        return sql.toString();
    }

    /** 类型白名单;不支持的类型直接拒绝而不是猜测(不允许 varchar(255) 这类带参数的原始类型) */
    static String sqlType(String type)
    {
        String sql = type == null ? null : COLUMN_TYPES.get(type.trim().toLowerCase(Locale.ROOT));
        if (sql == null)
        {
            throw new ServiceException("不支持的字段类型: " + type + ",可选: " + COLUMN_TYPES.keySet());
        }
        return sql;
    }

    /** 默认值白名单:now() / gen_random_uuid() / 数字 / true / false */
    static String defaultValueSql(String value)
    {
        if (value == null || value.isBlank())
        {
            return null;
        }
        String trimmed = value.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (EXPRESSION_DEFAULTS.contains(lower))
        {
            return lower;
        }
        if (NUMERIC_DEFAULT_PATTERN.matcher(trimmed).matches() || "true".equals(lower) || "false".equals(lower))
        {
            return lower;
        }
        throw new ServiceException("不支持的默认值: " + value + ",仅支持 now()/gen_random_uuid()/数字/true/false");
    }

    static void validateIdentifier(String name, String what)
    {
        if (name == null || !IDENTIFIER_PATTERN.matcher(name).matches())
        {
            throw new ServiceException(what + "不合法: " + name + "(小写字母开头,仅小写字母/数字/下划线,最长 63)");
        }
    }

    private static void requireAppId(long appId)
    {
        if (appId <= 0)
        {
            throw new ServiceException("应用 ID 不合法: " + appId);
        }
    }

    private static String quote(String identifier)
    {
        validateIdentifier(identifier, "标识符");
        return "\"" + identifier + "\"";
    }

    private String qualified(long appId, String table)
    {
        requireAppId(appId);
        validateIdentifier(table, "表名");
        return quote(schemaName(appId)) + "." + quote(table);
    }

    private byte[] jwtSecretBytes()
    {
        String secret = properties.getJwtSecret();
        if (secret == null || secret.length() < MIN_JWT_SECRET_LENGTH)
        {
            throw new ServiceException("应用数据层 jwt-secret 未配置或不足 " + MIN_JWT_SECRET_LENGTH
                    + " 字符(HS256 密钥长度要求,须与部署栈 APP_DATA_JWT_SECRET 一致)");
        }
        return secret.getBytes(StandardCharsets.UTF_8);
    }

    private void executeStatements(List<String> statements)
    {
        requireEnabled();
        try (Connection connection = openConnection())
        {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement())
            {
                for (String sql : statements)
                {
                    statement.execute(sql);
                }
                connection.commit();
            }
            catch (SQLException e)
            {
                connection.rollback();
                throw e;
            }
        }
        catch (SQLException e)
        {
            throw new ServiceException("应用数据层执行失败: " + e.getMessage());
        }
    }

    private Connection openConnection() throws SQLException
    {
        DriverManager.setLoginTimeout(LOGIN_TIMEOUT_SECONDS);
        return DriverManager.getConnection(properties.getJdbcUrl(), properties.getUsername(),
                properties.getPassword());
    }

    private void requireEnabled()
    {
        if (!properties.isEnabled())
        {
            throw new ServiceException("应用数据层未启用(ruoyi.ai.app-data.enabled=false)");
        }
        if (properties.getJdbcUrl() == null || properties.getJdbcUrl().isBlank())
        {
            throw new ServiceException("应用数据层未配置 jdbc-url");
        }
    }
}
