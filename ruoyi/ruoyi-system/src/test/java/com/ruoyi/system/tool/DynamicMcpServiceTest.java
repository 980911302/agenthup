package com.ruoyi.system.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.ruoyi.common.utils.EncryptUtils;
import com.ruoyi.system.domain.AiMcpServer;
import io.modelcontextprotocol.client.McpSyncClient;

/**
 * 验证 HTTP / SSE 模式 MCP 客户端会正确解密并附带 env 中配置的请求头。
 */
@ExtendWith(MockitoExtension.class)
class DynamicMcpServiceTest
{
    @Mock
    private EncryptUtils encryptUtils;

    @Mock
    private AiToolProperties aiToolProperties;

    @InjectMocks
    private DynamicMcpService service;

    @Test
    void parseHttpHeadersTrimsAndSkipsBlankEntries()
    {
        when(encryptUtils.decrypt("cipher"))
            .thenReturn("{\" Authorization \":\" Bearer as_sk_123 \",\"X-API-Key\":\"k1\",\"\":\"ignored\",\"EmptyVal\":\"   \"}");

        AiMcpServer server = new AiMcpServer();
        server.setEnv("cipher");

        Map<String, String> headers = service.parseHttpHeaders(server);
        assertEquals(2, headers.size());
        assertEquals("Bearer as_sk_123", headers.get("Authorization"));
        assertEquals("k1", headers.get("X-API-Key"));
    }

    @Test
    void parseHttpHeadersReturnsEmptyWhenEnvBlank()
    {
        AiMcpServer server = new AiMcpServer();
        server.setEnv("   ");
        assertTrue(service.parseHttpHeaders(server).isEmpty());
    }

    @Test
    void httpTransportSendsDecryptedHeadersOnWire() throws Exception
    {
        when(aiToolProperties.getMcpRequestTimeoutMs()).thenReturn(3000L);
        when(aiToolProperties.getMcpInitTimeoutMs()).thenReturn(3000L);
        when(encryptUtils.decrypt("enc-http"))
            .thenReturn("{\"Authorization\":\"Bearer as_sk_test_123\",\"X-Custom-Header\":\"demo\"}");

        AtomicReference<Headers> captured = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        HttpServer httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpServer.createContext("/mcp", exchange -> {
            captured.set(exchange.getRequestHeaders());
            latch.countDown();
            byte[] body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32000,\"message\":\"probe\"}}"
                .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(400, body.length);
            try (OutputStream os = exchange.getResponseBody())
            {
                os.write(body);
            }
        });
        httpServer.start();

        McpSyncClient client = null;
        try
        {
            AiMcpServer server = new AiMcpServer();
            server.setServerName("anysearch-test");
            server.setServerCode("anysearch-test");
            server.setTransport("HTTP");
            server.setEndpoint("http://127.0.0.1:" + httpServer.getAddress().getPort() + "/mcp");
            server.setEnv("enc-http");

            client = service.createClient(server);
            try
            {
                client.initialize();
            }
            catch (Exception ignored)
            {
                // 400 探测响应仅用于截获真实发出的 HTTP 请求头
            }

            assertTrue(latch.await(3, TimeUnit.SECONDS), "应收到 MCP HTTP 请求");
            Headers headers = captured.get();
            assertEquals("Bearer as_sk_test_123", headers.getFirst("Authorization"));
            assertEquals("demo", headers.getFirst("X-Custom-Header"));
        }
        finally
        {
            if (client != null)
            {
                try { client.closeGracefully(); } catch (Exception ignored) {}
            }
            httpServer.stop(0);
        }
    }

    @Test
    void httpTransportPreservesTrailingSlashPathAndSendsApiKeyHeader() throws Exception
    {
        when(aiToolProperties.getMcpRequestTimeoutMs()).thenReturn(3000L);
        when(aiToolProperties.getMcpInitTimeoutMs()).thenReturn(3000L);
        when(encryptUtils.decrypt("enc-dtk"))
            .thenReturn("{\"X-API-Key\":\"dtk_secret_123\"}");

        AtomicReference<String> capturedPath = new AtomicReference<>();
        AtomicReference<Headers> capturedHeaders = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        HttpServer httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpServer.createContext("/", exchange -> {
            capturedPath.set(exchange.getRequestURI().getRawPath());
            capturedHeaders.set(exchange.getRequestHeaders());
            latch.countDown();
            byte[] body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32000,\"message\":\"probe\"}}"
                .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(400, body.length);
            try (OutputStream os = exchange.getResponseBody())
            {
                os.write(body);
            }
        });
        httpServer.start();

        McpSyncClient client = null;
        try
        {
            AiMcpServer server = new AiMcpServer();
            server.setServerName("dtk");
            server.setServerCode("dtk");
            server.setTransport("HTTP");
            server.setEndpoint("http://127.0.0.1:" + httpServer.getAddress().getPort() + "/mcp/");
            server.setEnv("enc-dtk");

            client = service.createClient(server);
            try
            {
                client.initialize();
            }
            catch (Exception ignored)
            {
                // 400 探测响应仅用于验证实际请求路径与请求头
            }

            assertTrue(latch.await(3, TimeUnit.SECONDS), "应收到 MCP HTTP 请求");
            assertEquals("/mcp/", capturedPath.get(), "末尾斜杠路径应原样保留，不能被 SDK 默认 /mcp 覆盖");
            assertEquals("dtk_secret_123", capturedHeaders.get().getFirst("X-API-Key"));
        }
        finally
        {
            if (client != null)
            {
                try { client.closeGracefully(); } catch (Exception ignored) {}
            }
            httpServer.stop(0);
        }
    }

    @Test
    void sseTransportSendsDecryptedHeadersOnWire() throws Exception
    {
        when(aiToolProperties.getMcpRequestTimeoutMs()).thenReturn(3000L);
        when(aiToolProperties.getMcpInitTimeoutMs()).thenReturn(3000L);
        when(encryptUtils.decrypt("enc-sse"))
            .thenReturn("{\"Authorization\":\"Bearer sse_token_999\"}");

        AtomicReference<Headers> captured = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        HttpServer httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpServer.createContext("/sse", exchange -> {
            captured.set(exchange.getRequestHeaders());
            latch.countDown();
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
        });
        httpServer.start();

        McpSyncClient client = null;
        try
        {
            AiMcpServer server = new AiMcpServer();
            server.setServerName("sse-test");
            server.setServerCode("sse-test");
            server.setTransport("SSE");
            server.setEndpoint("http://127.0.0.1:" + httpServer.getAddress().getPort());
            server.setEnv("enc-sse");

            client = service.createClient(server);
            try
            {
                client.initialize();
            }
            catch (Exception ignored)
            {
                // 401 探测响应仅用于截获真实发出的 SSE 握手请求头
            }

            assertTrue(latch.await(3, TimeUnit.SECONDS), "应收到 MCP SSE 握手请求");
            assertEquals("Bearer sse_token_999", captured.get().getFirst("Authorization"));
        }
        finally
        {
            if (client != null)
            {
                try { client.closeGracefully(); } catch (Exception ignored) {}
            }
            httpServer.stop(0);
        }
    }
}
