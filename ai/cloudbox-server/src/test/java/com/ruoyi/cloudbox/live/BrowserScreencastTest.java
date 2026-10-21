package com.ruoyi.cloudbox.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;

/**
 * 实时流的时序契约:开播/停播跟着观看者走、每帧必 ack、ack 限帧率、断线重连后恢复、
 * 浏览器挂了放人、慢观看者只拿最新帧。浏览器换成假驱动,时间参数缩到毫秒级。
 */
class BrowserScreencastTest
{
    private final FakeDriver driver = new FakeDriver();
    private final List<BrowserScreencast> hubs = new ArrayList<>();

    @AfterEach
    void closeHubs()
    {
        hubs.forEach(BrowserScreencast::close);
    }

    // ---------------------------------------------------------------- 生命周期

    @Test
    void firstViewerStartsTheScreencastAndTheLastOneStopsItAfterGrace() throws Exception
    {
        BrowserScreencast hub = hub(options().build());

        BrowserScreencast.Viewer first = hub.join();
        BrowserScreencast.Viewer second = hub.join();
        assertEquals(1, driver.starts.get(), "全进程只开一路,第二个观看者共享");

        first.close();
        second.close();
        assertTrue(driver.stops.isEmpty(), "宽限期内不停:切档、刷新会在一两秒内重连");
        awaitTrue(() -> driver.stops.size() == 1, "最后一个观看者走后应停播");
        assertEquals(0, viewers(hub));
    }

    @Test
    void rejoiningWithinGraceKeepsTheSameScreencast() throws Exception
    {
        BrowserScreencast hub = hub(options().stopGraceMs(300).build());

        hub.join().close();
        BrowserScreencast.Viewer again = hub.join();
        Thread.sleep(450);

        assertTrue(driver.stops.isEmpty(), "宽限期内回来的观看者不该触发停播");
        assertEquals(1, driver.starts.get(), "也不该重新开播");
        again.close();
    }

    @Test
    void joinFailsFastWhenTheBrowserIsOffline()
    {
        driver.startFailure = new ServiceException("连接 Chromium 调试端口失败");
        BrowserScreencast hub = hub(options().build());

        ServiceException error = assertThrows(ServiceException.class, hub::join);
        assertTrue(error.getMessage().contains("Chromium"), error.getMessage());
        assertEquals(0, viewers(hub), "开播失败的观看者不能占着名额");
    }

    @Test
    void viewerLimitIsEnforced() throws Exception
    {
        BrowserScreencast hub = hub(options().maxViewers(2).build());
        BrowserScreencast.Viewer a = hub.join();
        hub.join();

        assertThrows(ServiceException.class, hub::join, "超过上限要拒绝,而不是无限占线程");
        a.close();
        assertNotNull(hub.join(), "有人离开后名额要还回来");
    }

    @Test
    void closingTheHubReleasesWaitingViewers() throws Exception
    {
        BrowserScreencast hub = hub(options().build());
        BrowserScreencast.Viewer viewer = hub.join();
        AtomicReference<Object> result = new AtomicReference<>("pending");
        Thread waiter = new Thread(() -> {
            try
            {
                result.set(viewer.next(-1));
            }
            catch (InterruptedException e)
            {
                result.set(e);
            }
        });
        waiter.start();

        hub.close();
        waiter.join(2000);

        assertFalse(waiter.isAlive(), "停机时等帧的请求线程必须被放回去");
        assertNull(result.get());
    }

    // ---------------------------------------------------------------- ack

    @Test
    void everyFrameIsAcked() throws Exception
    {
        BrowserScreencast hub = hub(options().maxFps(0).build());
        hub.join();

        for (int session = 1; session <= 5; session++)
        {
            driver.push(session, jpeg("f" + session));
        }

        awaitTrue(() -> driver.acks.size() == 5, "每一帧都要 ack,不 ack Chromium 就停推");
        assertEquals(List.of(1, 2, 3, 4, 5), driver.acks);
    }

    @Test
    void acksArePacedToTheFrameRateCap() throws Exception
    {
        BrowserScreencast hub = hub(options().maxFps(10).build());
        hub.join();

        long pushedAt = millis();
        driver.push(1, jpeg("a"));
        driver.push(2, jpeg("b"));
        driver.push(3, jpeg("c"));

        awaitTrue(() -> driver.acks.size() == 3, "三帧都要 ack");
        List<Long> at = driver.ackTimes;
        assertTrue(at.get(0) - pushedAt < 80, "第一帧不用等,马上 ack");
        assertTrue(at.get(2) - at.get(0) >= 180,
                "10fps 上限下 ack 至少间隔 100ms,实际: " + (at.get(2) - at.get(0)) + "ms");
    }

    // ---------------------------------------------------------------- 帧

    @Test
    void slowViewerOnlyGetsTheLatestFrame() throws Exception
    {
        BrowserScreencast hub = hub(options().maxFps(0).build());
        BrowserScreencast.Viewer viewer = hub.join();

        driver.push(1, jpeg("old"));
        driver.push(2, jpeg("older-than-new"));
        driver.push(3, jpeg("new"));

        awaitTrue(() -> text(nextQuietly(viewer, -1)).equals("new"), "慢观看者直接拿最新一帧,不排队补看旧的");
    }

    @Test
    void pumpWritesMjpegUntilTheHubCloses() throws Exception
    {
        BrowserScreencast hub = hub(options().build());
        BrowserScreencast.Viewer viewer = hub.join();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Thread pump = new Thread(() -> {
            try (viewer)
            {
                viewer.pumpTo(out);
            }
            catch (Exception ignored)
            {
                // 断言看输出
            }
        });
        pump.start();

        driver.push(1, jpeg("A"));
        awaitTrue(() -> out.toString(StandardCharsets.ISO_8859_1).contains("A\r\n--cloudboxframe"), "第一帧应写出");
        driver.push(2, jpeg("B"));
        awaitTrue(() -> out.toString(StandardCharsets.ISO_8859_1).contains("B\r\n--cloudboxframe"), "第二帧应写出");
        hub.close();
        pump.join(2000);

        assertFalse(pump.isAlive(), "服务停止时流要收尾,请求线程归还");
        String part = "\r\n--cloudboxframe\r\nContent-Type: image/jpeg\r\n\r\n";
        assertEquals("--cloudboxframe\r\nContent-Type: image/jpeg\r\n\r\n" + "A" + part + "B" + part,
                out.toString(StandardCharsets.ISO_8859_1));
    }

    @Test
    void disconnectedClientGivesBackItsSeatAndTheScreencastStops() throws Exception
    {
        BrowserScreencast hub = hub(options().build());
        BrowserScreencast.Viewer viewer = hub.join();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread pump = new Thread(() -> {
            try (viewer)
            {
                viewer.pumpTo(new BrokenPipe());
            }
            catch (Throwable e)
            {
                failure.set(e);
            }
        });
        pump.start();

        driver.push(1, jpeg("A"));
        pump.join(2000);

        assertTrue(failure.get() instanceof IOException, "对方断开表现为写失败: " + failure.get());
        assertEquals(0, viewers(hub), "断开的观看者要让出名额");
        awaitTrue(() -> driver.stops.size() == 1, "最后一个观看者断开后要停播");
    }

    @Test
    void idleStreamIsKeptAliveWithAFreshCapture() throws Exception
    {
        driver.captureBehavior = () -> CompletableFuture.completedFuture(jpeg("still"));
        BrowserScreencast hub = hub(options().keepAliveMs(150).build());
        BrowserScreencast.Viewer viewer = hub.join();

        driver.push(1, jpeg("A"));
        BrowserScreencast.Frame first = awaitFrame(viewer, -1, "A");

        // 画面静止时要补发一帧(现拍的),给链路保活
        BrowserScreencast.Frame keepAlive = awaitFrame(viewer, first.seq(), "still");
        assertTrue(keepAlive.seq() > first.seq(), "补发的帧占新序号,观看者才会再写一遍");
        assertTrue(driver.captures.get() >= 1);
    }

    @Test
    void captureOlderThanAFreshScreencastFrameIsDiscarded() throws Exception
    {
        CompletableFuture<byte[]> slowCapture = new CompletableFuture<>();
        driver.captureBehavior = () -> slowCapture;
        // 开播后 settle 内没有帧 → 补拍;补拍途中推流帧先到
        BrowserScreencast hub = hub(options().settleMs(20).build());
        BrowserScreencast.Viewer viewer = hub.join();
        awaitTrue(() -> driver.captures.get() == 1, "开播后迟迟没帧应补拍一张垫底");

        driver.push(1, jpeg("fresh"));
        awaitFrame(viewer, -1, "fresh");
        slowCapture.complete(jpeg("stale"));
        Thread.sleep(100);

        assertEquals("fresh", text(viewer.next(-1)), "比推流帧更早请求的补拍不能把画面拉回去");
    }

    @Test
    void oldChromiumGetsASettleCaptureAfterABurst() throws Exception
    {
        driver.captureBehavior = () -> CompletableFuture.completedFuture(jpeg("settled"));
        BrowserScreencast hub = hub(options().maxFps(10).settleMs(50).keepAliveMs(5000).build());
        BrowserScreencast.Viewer viewer = hub.join();
        int capturesBeforeBurst = driver.captures.get();

        // 旧版 Chromium 不认 maxFramesInFlight:ack 还没回去就连推三帧,第四帧(真正的最后状态)被它丢了
        driver.push(1, jpeg("1"));
        driver.push(2, jpeg("2"));
        driver.push(3, jpeg("3"));

        awaitTrue(() -> driver.captures.get() > capturesBeforeBurst, "这阵变化结束后要补拍一张收尾");
        awaitFrame(viewer, -1, "settled");
    }

    @Test
    void chromiumThatHonorsFramesInFlightNeedsNoSettleCapture() throws Exception
    {
        BrowserScreencast hub = hub(options().maxFps(10).settleMs(50).keepAliveMs(5000).build());
        hub.join();

        // 新版:每帧都等上一帧的 ack 回去才推,在途永远只有一帧
        for (int session = 1; session <= 3; session++)
        {
            int expected = session;
            driver.push(session, jpeg(String.valueOf(session)));
            awaitTrue(() -> driver.acks.size() == expected, "等 ack 回去再推下一帧");
        }
        int capturesAfterBurst = driver.captures.get();
        Thread.sleep(300);

        assertEquals(capturesAfterBurst, driver.captures.get(), "最后一帧不会被丢,不该多拍一张");
    }

    // ---------------------------------------------------------------- 故障

    @Test
    void reconnectRestartsTheScreencastOnTheNewConnection() throws Exception
    {
        BrowserScreencast hub = hub(options().build());
        hub.join();
        assertEquals(1, driver.starts.get());

        // Chromium 重启 / tab 被关后 CdpClient 连到了新的 target:旧连接上那一路已作废
        driver.generation = 2;

        awaitTrue(() -> driver.starts.get() == 2, "看门狗应在新连接上重新开播");
    }

    @Test
    void browserDownTooLongReleasesViewersSoThePanelFallsBack() throws Exception
    {
        BrowserScreencast hub = hub(options().failGraceMs(150).build());
        BrowserScreencast.Viewer viewer = hub.join();
        driver.push(1, jpeg("A"));
        BrowserScreencast.Frame frame = awaitFrame(viewer, -1, "A");

        driver.connected = false;
        driver.startFailure = new ServiceException("Chromium 不在了");
        long started = millis();
        BrowserScreencast.Frame next = viewer.next(frame.seq());

        assertNull(next, "浏览器长时间连不上:放走观看者,让面板退回轮询显示离线");
        assertTrue(millis() - started >= 150, "但要先给 failGrace 的时间恢复,不能一抖就断");
    }

    @Test
    void repeatedCaptureFailuresWhileIdleReleaseViewers() throws Exception
    {
        // 连接还在、推流停了、补拍也拍不到(渲染进程崩了):手里那张已经不是「现在」
        driver.captureBehavior = () -> CompletableFuture.failedFuture(new ServiceException("拍不到"));
        BrowserScreencast hub = hub(options().keepAliveMs(60).failGraceMs(150).build());
        BrowserScreencast.Viewer viewer = hub.join();
        driver.push(1, jpeg("A"));
        awaitFrame(viewer, -1, "A");

        BrowserScreencast.Frame seen = null;
        long deadline = millis() + 3000;
        while (millis() < deadline)
        {
            BrowserScreencast.Frame next = viewer.next(seen == null ? -1 : seen.seq());
            if (next == null)
            {
                return;
            }
            seen = next;
        }
        throw new AssertionError("补拍一直失败时应放走观看者");
    }

    // ================================================================ 工具

    private BrowserScreencast hub(BrowserScreencast.Options options)
    {
        BrowserScreencast hub = new BrowserScreencast(driver, options);
        hubs.add(hub);
        return hub;
    }

    private static OptionsBuilder options()
    {
        return new OptionsBuilder();
    }

    private static int viewers(BrowserScreencast hub)
    {
        return (Integer) hub.describe().get("viewers");
    }

    private static BrowserScreencast.Frame nextQuietly(BrowserScreencast.Viewer viewer, long after)
    {
        try
        {
            return viewer.next(after);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static BrowserScreencast.Frame awaitFrame(BrowserScreencast.Viewer viewer, long after, String expected)
            throws InterruptedException
    {
        long deadline = millis() + 3000;
        long seen = after;
        while (millis() < deadline)
        {
            BrowserScreencast.Frame frame = viewer.next(seen);
            assertNotNull(frame, "等 " + expected + " 时流意外结束");
            if (expected.equals(text(frame)))
            {
                return frame;
            }
            seen = frame.seq();
        }
        throw new AssertionError("3 秒内没等到帧 " + expected);
    }

    private static void awaitTrue(BooleanSupplier condition, String message) throws InterruptedException
    {
        long deadline = millis() + 3000;
        while (millis() < deadline)
        {
            if (condition.getAsBoolean())
            {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError(message);
    }

    private static byte[] jpeg(String marker)
    {
        return marker.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static String text(BrowserScreencast.Frame frame)
    {
        return frame == null ? "" : new String(frame.jpeg(), StandardCharsets.ISO_8859_1);
    }

    private static long millis()
    {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
    }

    /** 测试用参数:各种等待缩到几十毫秒,保活拉长,免得补帧搅进断言 */
    private static final class OptionsBuilder
    {
        private int maxFps = 0;
        private int maxViewers = 4;
        private long keepAliveMs = 10_000;
        private long stopGraceMs = 120;
        private long failGraceMs = 300;
        private long settleMs = 2_000;

        OptionsBuilder maxFps(int value)
        {
            maxFps = value;
            return this;
        }

        OptionsBuilder maxViewers(int value)
        {
            maxViewers = value;
            return this;
        }

        OptionsBuilder keepAliveMs(long value)
        {
            keepAliveMs = value;
            return this;
        }

        OptionsBuilder stopGraceMs(long value)
        {
            stopGraceMs = value;
            return this;
        }

        OptionsBuilder failGraceMs(long value)
        {
            failGraceMs = value;
            return this;
        }

        OptionsBuilder settleMs(long value)
        {
            settleMs = value;
            return this;
        }

        BrowserScreencast.Options build()
        {
            return new BrowserScreencast.Options(1280, 800, 70, maxFps, maxViewers,
                    keepAliveMs, 200, 2_000, stopGraceMs, failGraceMs, settleMs, 25);
        }
    }

    /** 写第二次就断:模拟客户端在第一帧之前已经走了 */
    private static final class BrokenPipe extends OutputStream
    {
        private int writes;

        @Override
        public void write(int b) throws IOException
        {
            write(new byte[] { (byte) b }, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException
        {
            if (++writes > 1)
            {
                throw new IOException("Broken pipe");
            }
        }
    }

    /** 假浏览器:记下开播/停播/ack/补拍,推帧由测试手动触发 */
    static final class FakeDriver implements ScreencastDriver
    {
        volatile long generation = 1;
        volatile boolean connected = true;
        volatile RuntimeException startFailure;
        volatile Supplier<CompletableFuture<byte[]>> captureBehavior = CompletableFuture::new;
        final AtomicInteger starts = new AtomicInteger();
        final List<Long> stops = new CopyOnWriteArrayList<>();
        final List<Integer> acks = new CopyOnWriteArrayList<>();
        final List<Long> ackTimes = new CopyOnWriteArrayList<>();
        final AtomicInteger captures = new AtomicInteger();
        private volatile Consumer<JSONObject> handler;

        @Override
        public long connectionGeneration()
        {
            return generation;
        }

        @Override
        public boolean isConnected()
        {
            return connected;
        }

        @Override
        public AutoCloseable onFrame(Consumer<JSONObject> frameHandler)
        {
            handler = frameHandler;
            return () -> handler = null;
        }

        @Override
        public long start(int maxWidth, int maxHeight, int quality)
        {
            starts.incrementAndGet();
            RuntimeException failure = startFailure;
            if (failure != null)
            {
                throw failure;
            }
            connected = true;
            return generation;
        }

        @Override
        public void stop(long stoppedGeneration)
        {
            stops.add(stoppedGeneration);
        }

        @Override
        public void ack(int sessionId)
        {
            ackTimes.add(millis());
            acks.add(sessionId);
        }

        @Override
        public CompletableFuture<byte[]> capture(int quality, long timeoutMs)
        {
            captures.incrementAndGet();
            return captureBehavior.get();
        }

        void push(int sessionId, byte[] jpeg)
        {
            JSONObject params = new JSONObject();
            params.put("sessionId", sessionId);
            params.put("data", Base64.getEncoder().encodeToString(jpeg));
            Consumer<JSONObject> current = handler;
            assertNotNull(current, "开播前就推帧:测试写错了");
            current.accept(params);
        }
    }
}
