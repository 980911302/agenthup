package com.ruoyi.cloudbox.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.ruoyi.cloudbox.CloudboxProperties;
import com.ruoyi.cloudbox.browser.BrowserSession;
import com.ruoyi.cloudbox.browser.CdpClient;
import com.ruoyi.cloudbox.desktop.DesktopTools;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.tool.AiToolProperties;

/**
 * {@code GET /live/stream} 的接口契约。面板按状态码分流:404 = 节点不支持(一直轮询)、
 * 503 = 此刻开不了播(轮询 + 退避重试)、200 = 流。响应头决定了链路上会不会被缓冲、缓存。
 */
class LiveStreamEndpointTest
{
    private final BrowserScreencastTest.FakeDriver driver = new BrowserScreencastTest.FakeDriver();
    private final CloudboxProperties props = new CloudboxProperties();
    private final CdpClient cdp = new CdpClient("http://127.0.0.1:9", 500);
    private BrowserScreencast screencast;

    @AfterEach
    void close()
    {
        if (screencast != null)
        {
            screencast.close();
        }
        cdp.close();
    }

    private LiveViewController controller()
    {
        props.getDesktop().setEnabled(false);
        AiToolProperties aiToolProperties = new AiToolProperties();
        screencast = new BrowserScreencast(driver, new BrowserScreencast.Options(1280, 800, 70, 0, 4,
                10_000, 200, 2_000, 100, 300, 2_000, 25));
        return new LiveViewController(new BrowserSession(cdp, props, aiToolProperties),
                new DesktopTools(aiToolProperties, props), props, new LiveActivity(1280, 800), screencast);
    }

    private static MockHttpServletRequest request(String method)
    {
        return new MockHttpServletRequest(method, "/live/stream");
    }

    @Test
    void disabledStreamAnswers404LikeAnOldNode() throws Exception
    {
        props.getLive().setStreamEnabled(false);
        MockHttpServletResponse response = new MockHttpServletResponse();

        controller().stream(request("GET"), response);

        assertEquals(404, response.getStatus(), "关掉流时要与旧节点同一个表现,面板才会退回轮询");
        assertEquals(0, driver.starts.get(), "关掉了就不该碰浏览器");
    }

    @Test
    void headRequestAnswersHeadersWithoutStreaming() throws Exception
    {
        MockHttpServletResponse response = new MockHttpServletResponse();

        controller().stream(request("HEAD"), response);

        assertEquals(200, response.getStatus());
        assertTrue(response.getContentType().startsWith("multipart/x-mixed-replace"));
        assertEquals(0, response.getContentAsByteArray().length);
        assertEquals(0, driver.starts.get(), "HEAD 的响应体被丢弃,照常推流的话线程永远回不来");
    }

    @Test
    void offlineBrowserAnswers503WithTheReason() throws Exception
    {
        driver.startFailure = new ServiceException("连接 Chromium 调试端口失败");
        MockHttpServletResponse response = new MockHttpServletResponse();

        controller().stream(request("GET"), response);

        assertEquals(503, response.getStatus());
        assertTrue(response.getContentType().startsWith("application/json"));
        assertTrue(response.getContentAsString(StandardCharsets.UTF_8).contains("Chromium"),
                "原因要带给面板显示");
    }

    @Test
    void streamsUnbufferedUncachedMjpegUntilTheServiceStops() throws Exception
    {
        LiveViewController controller = controller();
        MockHttpServletResponse response = new MockHttpServletResponse();
        Thread request = new Thread(() -> {
            try
            {
                controller.stream(request("GET"), response);
            }
            catch (Exception ignored)
            {
                // 断言看响应
            }
        });
        request.start();

        awaitTrue(() -> driver.starts.get() == 1, "有人看就开播");
        @SuppressWarnings("unchecked")
        Map<String, Object> stream = (Map<String, Object>) controller.state().get("stream");
        assertEquals(Boolean.TRUE, stream.get("enabled"));
        assertEquals(1, stream.get("viewers"), "状态接口要能看到有几个人在看");

        driver.push(1, "JPEG-A".getBytes(StandardCharsets.ISO_8859_1));
        awaitTrue(() -> new String(response.getContentAsByteArray(), StandardCharsets.ISO_8859_1)
                .contains("JPEG-A\r\n--cloudboxframe"), "帧应写进响应");
        screencast.close();
        request.join(2000);

        assertFalse(request.isAlive(), "服务停止时请求线程要归还");
        assertEquals(200, response.getStatus());
        assertEquals("multipart/x-mixed-replace; boundary=cloudboxframe", response.getContentType());
        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertEquals("no", response.getHeader("X-Accel-Buffering"), "nginx 逐帧放行,不缓冲");
    }

    private static void awaitTrue(BooleanSupplier condition, String message) throws InterruptedException
    {
        long deadline = TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) + 3000;
        while (TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) < deadline)
        {
            if (condition.getAsBoolean())
            {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError(message);
    }
}
