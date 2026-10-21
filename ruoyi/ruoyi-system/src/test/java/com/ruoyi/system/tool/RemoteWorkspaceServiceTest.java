package com.ruoyi.system.tool;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

/**
 * 远端 /ws 客户端契约:stat 读顶层字段、import/write 带正确的 path/query 与原始 body。
 */
class RemoteWorkspaceServiceTest
{
    private HttpServer server;
    private RemoteWorkspaceService service;
    private final AtomicReference<String> lastQuery = new AtomicReference<>();
    private final AtomicReference<byte[]> lastBody = new AtomicReference<>();

    @BeforeEach
    void setUp() throws Exception
    {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ws/stat", exchange -> {
            lastQuery.set(exchange.getRequestURI().getRawQuery());
            byte[] body = "{\"code\":200,\"exists\":true,\"dir\":false,\"size\":12,\"mtime\":3}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody())
            {
                out.write(body);
            }
        });
        server.createContext("/ws/import", exchange -> {
            lastQuery.set(exchange.getRequestURI().getRawQuery());
            lastBody.set(exchange.getRequestBody().readAllBytes());
            byte[] body = "{\"code\":200,\"imported\":3,\"skipped\":1}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody())
            {
                out.write(body);
            }
        });
        server.createContext("/ws/write", exchange -> {
            lastQuery.set(exchange.getRequestURI().getRawQuery());
            lastBody.set(exchange.getRequestBody().readAllBytes());
            byte[] body = "{\"code\":200,\"path\":\"app/x\",\"size\":3}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody())
            {
                out.write(body);
            }
        });
        server.start();

        AiToolProperties props = new AiToolProperties();
        props.setExecToolsMode("mcp");
        props.setRemoteWorkspaceBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        service = new RemoteWorkspaceService(props);
    }

    @AfterEach
    void tearDown()
    {
        if (server != null)
        {
            server.stop(0);
        }
    }

    @Test
    void statReadsFlattenedFields()
    {
        Map<String, Object> stat = service.stat("project-1", "app/index.html");

        assertEquals(true, stat.get("exists"));
        assertEquals(false, stat.get("dir"));
        assertEquals(12L, ((Number) stat.get("size")).longValue());
        assertTrue(lastQuery.get().contains("path=app%2Findex.html"), lastQuery.get());
    }

    @Test
    void importPostsRawZipWithSkipFlag()
    {
        service.importZip("project-1", "app", new byte[] {1, 2, 3}, true);

        assertArrayEquals(new byte[] {1, 2, 3}, lastBody.get());
        assertTrue(lastQuery.get().contains("path=app"), lastQuery.get());
        assertTrue(lastQuery.get().contains("skipExisting=true"), lastQuery.get());
    }

    @Test
    void writePostsRawBytesToPath()
    {
        service.write("project-1", "app/agenthub.app.json", "{}".getBytes(StandardCharsets.UTF_8));

        assertArrayEquals("{}".getBytes(StandardCharsets.UTF_8), lastBody.get());
        assertTrue(lastQuery.get().contains("path=app%2Fagenthub.app.json"), lastQuery.get());
    }
}
