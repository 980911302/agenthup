package com.ruoyi.system.ai.appdata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 应用数据层端到端验证(需要真实栈,默认跳过)。
 *
 * <p>运行方式(先起栈,见 deploy/supabase/README.md):
 * <pre>
 * cd deploy/supabase && cp .env.example .env && docker compose up -d --wait
 *
 * AI_APP_DATA_IT=true \
 * AI_APP_DATA_PASSWORD=与 .env 的 POSTGRES_PASSWORD 一致 \
 * AI_APP_DATA_JWT_SECRET=与 .env 的 APP_DATA_JWT_SECRET 一致 \
 * mvn -pl ruoyi/ruoyi-system -am test -Dtest=AppDataServiceLiveTest
 * </pre>
 *
 * <p>覆盖:供给 → 建表/加列 → 列表 → 签发令牌 → 经 PostgREST 读写 → 跨应用隔离 → 回收。
 */
@EnabledIfEnvironmentVariable(named = "AI_APP_DATA_IT", matches = "true")
class AppDataServiceLiveTest
{
    @Test
    void provisionBuildMintAccessAndDropRoundTrip() throws Exception
    {
        AppDataProperties properties = liveProperties();
        AppDataService service = new AppDataService(properties);
        String publicUrl = env("AI_APP_DATA_PUBLIC_URL", "http://127.0.0.1:3100");

        long appId = 1_000_000 + ThreadLocalRandom.current().nextInt(8_000_000);
        long otherAppId = appId + 1_000_000;
        try
        {
            service.provision(appId);
            service.createTable(appId, "notes", List.of(new AppDataColumn("content", "text", false, null)));
            service.addColumn(appId, "notes", new AppDataColumn("status", "text", true, null));

            List<AppDataTable> tables = service.listTables(appId);
            assertEquals(1, tables.size(), String.valueOf(tables));
            assertEquals("notes", tables.get(0).name());
            assertTrue(tables.get(0).columns().stream().anyMatch(column -> "id".equals(column.name())),
                    String.valueOf(tables));
            assertTrue(tables.get(0).columns().stream().anyMatch(column -> "created_at".equals(column.name())),
                    String.valueOf(tables));
            assertTrue(tables.get(0).columns().stream().anyMatch(column -> "status".equals(column.name())),
                    String.valueOf(tables));

            AppDataToken token = service.mintToken(appId, 1024, "preview");
            HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

            // 写入(令牌 + Content-Profile)
            HttpResponse<String> insert = sendAwaitingSchema(client, HttpRequest.newBuilder(URI.create(publicUrl + "/notes"))
                    .header("Authorization", "Bearer " + token.token())
                    .header("Content-Profile", "app_" + appId)
                    .header("Content-Type", "application/json")
                    .header("Prefer", "return=representation")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"content\":\"live test\"}"))
                    .build(), 201);
            assertTrue(insert.body().contains("live test"), insert.body());

            // 读取
            HttpResponse<String> select = sendAwaitingSchema(client, HttpRequest.newBuilder(URI.create(publicUrl + "/notes"))
                    .header("Authorization", "Bearer " + token.token())
                    .header("Accept-Profile", "app_" + appId)
                    .GET().build(), 200);
            assertTrue(select.body().contains("live test"), select.body());

            // 控制面只读浏览(预览面板「数据」页走的就是这两个方法):
            // 行数准确,行内容经 to_jsonb 拿回来字段名与值都可读,id 倒序(新的在前)
            assertEquals(1L, service.countRows(appId, "notes"), "行数应与写入一致");
            List<java.util.Map<String, Object>> rows = service.selectRows(appId, "notes", 50, 0);
            assertEquals(1, rows.size(), String.valueOf(rows));
            assertEquals("live test", rows.get(0).get("content"), String.valueOf(rows.get(0)));
            assertTrue(rows.get(0).containsKey("id") && rows.get(0).containsKey("created_at"),
                    "自动补的两列应出现在行数据里: " + rows.get(0));
            assertTrue(service.selectRows(appId, "notes", 50, 50).isEmpty(), "越过末页应返回空");

            // 隔离:同一令牌换到另一个应用的 profile 必须被拒(42501 权限错误)。
            // 对照应用也要建同名表:表不存在时 PostgREST 先返回 404(PGRST205),
            // 走不到权限判断,也就验证不了隔离本身
            service.provision(otherAppId);
            service.createTable(otherAppId, "notes", List.of(new AppDataColumn("content", "text", false, null)));
            HttpResponse<String> cross = sendAwaitingSchema(client, HttpRequest.newBuilder(URI.create(publicUrl + "/notes"))
                    .header("Authorization", "Bearer " + token.token())
                    .header("Accept-Profile", "app_" + otherAppId)
                    .GET().build(), 403);
            assertTrue(cross.body().contains("42501"), cross.body());

            // 回收:表与 schema 一并消失
            service.dropAppData(otherAppId);
            service.dropAppData(appId);
            assertFalse(schemaExists(properties, appId), "schema 应已被删除");
            assertFalse(schemaExists(properties, otherAppId), "schema 应已被删除");
        }
        finally
        {
            dropQuietly(service, otherAppId);
            dropQuietly(service, appId);
        }
    }

    /**
     * PostgREST 的 schema 缓存刷新是异步的:新供给的 schema(406/PGRST106)或新表(404/PGRST205)
     * 可能还没进缓存 —— 这两种响应都表示「还没轮到业务判断」,此时请求一定没有执行,可安全重试。
     */
    private HttpResponse<String> sendAwaitingSchema(HttpClient client, HttpRequest request, int expected)
            throws Exception
    {
        long deadline = System.currentTimeMillis() + 10_000L;
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        while (schemaCacheNotReady(response) && System.currentTimeMillis() < deadline)
        {
            Thread.sleep(200L);
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        }
        assertEquals(expected, response.statusCode(), response.body());
        return response;
    }

    private boolean schemaCacheNotReady(HttpResponse<String> response)
    {
        return response.statusCode() == 406
                || (response.statusCode() == 404 && response.body().contains("PGRST205"));
    }

    private boolean schemaExists(AppDataProperties properties, long appId) throws Exception
    {
        try (Connection connection = DriverManager.getConnection(properties.getJdbcUrl(),
                properties.getUsername(), properties.getPassword());
                PreparedStatement statement = connection
                        .prepareStatement("select 1 from pg_namespace where nspname = ?"))
        {
            statement.setString(1, "app_" + appId);
            try (ResultSet rs = statement.executeQuery())
            {
                return rs.next();
            }
        }
    }

    private void dropQuietly(AppDataService service, long appId)
    {
        try
        {
            service.dropAppData(appId);
        }
        catch (Exception ignored)
        {
            // 清理失败不掩盖主断言
        }
    }

    private static AppDataProperties liveProperties()
    {
        AppDataProperties properties = new AppDataProperties();
        properties.setEnabled(true);
        properties.setJdbcUrl(env("AI_APP_DATA_JDBC_URL", "jdbc:postgresql://127.0.0.1:5433/postgres"));
        properties.setUsername(env("AI_APP_DATA_USERNAME", "postgres"));
        properties.setPassword(env("AI_APP_DATA_PASSWORD", ""));
        properties.setJwtSecret(env("AI_APP_DATA_JWT_SECRET", ""));
        return properties;
    }

    private static String env(String name, String fallback)
    {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
