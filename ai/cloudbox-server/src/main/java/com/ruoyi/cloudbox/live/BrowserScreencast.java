package com.ruoyi.cloudbox.live;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.cloudbox.CloudboxProperties;
import com.ruoyi.common.exception.ServiceException;

/**
 * 「云电脑」面板浏览器档的实时流:全进程只开一路 CDP screencast,所有观看者共享。
 *
 * <p><b>为什么不是更快地轮询 /live/screen</b>:一次截图 = 一次往返,ZeroTier 上约 450ms,
 * 再怎么催也只有一秒一两帧。screencast 是 Chromium 主动推:合成器出一帧就编一张 JPEG 送来,
 * 帧率只受带宽与 {@code stream-max-fps} 限制。
 *
 * <p><b>线程模型</b>:浏览器侧的一切(开播/停播/ack/补拍/看门狗)只在一条 worker 线程上做,
 * 这些状态不用加锁;CDP 监听线程只把帧转交过来(它不能阻塞)。观看者各占一个请求线程,
 * 在 {@link #lock} 上等「比我手里新的一帧」—— 慢的观看者自然跳过中间帧、永远只写最新的,
 * 不会越积越多、越看越旧。
 *
 * <p><b>ack 与帧率</b>:每一帧都必须 ack,否则 Chromium 停推。ack 推迟到距上一个至少
 * 1/maxFps 秒再发,以此限帧率 —— 限的是 Chromium 编多少帧,而不是编完再丢。新版 Chromium
 * 认 {@code maxFramesInFlight=1 + sendLastFrame}:在途时只留最新一帧,ack 一到立刻补发,
 * 不丢最后一帧。旧版不认,在途满了直接丢帧,一阵变化的最后一帧可能正好被丢,画面停在
 * 「快加载完」的样子 —— 所以一旦看到多帧同时在途(即旧版),每阵变化结束后补拍一张收尾。
 *
 * <p><b>生命周期</b>:第一个观看者来了才开播;最后一个走了等 {@code stopGrace} 再停
 * (切档、刷新会在一两秒内重连,别让 Chromium 来回启停)。连接重建或换了 target,看门狗
 * 在新连接上重新开播;浏览器连不上超过 {@code failGrace},放走全部观看者 —— 面板据此退回
 * 轮询并显示离线,而不是对着一张旧画面以为还在直播。
 *
 * <p><b>断开检测的边界</b>:观看者的连接是同步写的,只有写的那一刻才知道对方走没走。
 * 画面在动时立刻发现;静止时靠每 {@code keepAlive} 一次的补帧发现,所以关掉面板后
 * screencast 最多再开约一个保活间隔 + {@code stopGrace}。静止页面不产生帧,这段时间几乎不花钱。
 */
public final class BrowserScreencast implements SmartLifecycle, AutoCloseable
{
    private static final Logger log = LoggerFactory.getLogger(BrowserScreencast.class);

    private static final long NO_ACK_YET = Long.MIN_VALUE;

    private final ScreencastDriver driver;
    private final Options options;
    private final ScheduledThreadPoolExecutor worker;

    // ---------------------------------------------------------------- 观看者侧(lock 保护)

    private final Object lock = new Object();
    private Frame latest;
    private long frameSeq;
    private int viewers;
    /** 放走全部观看者时 +1:观看者发现自己加入时的代数过期了就收场 */
    private long epoch;
    private boolean started;
    private boolean closed;

    // ---------------------------------------------------------------- worker 线程独占

    private AutoCloseable subscription;
    private boolean running;
    private long runningGeneration = -1;
    /** 从何时起在等画面(开播、或有人加入一路还没有画面的流);超过 failGrace 仍没有就算异常 */
    private long awaitingFrameSince;
    /**
     * 上一个 ack 的计划时刻,{@link #NO_ACK_YET} 表示还没有。单调时钟的原点是任意的(可以是负数),
     * 拿 0 当「没有」的话,第一个 ack 可能被推迟到很久以后 —— Chromium 就此停推。
     */
    private long lastAckDueAt = NO_ACK_YET;
    /** 已排队、尚未发出的 ack 数;开播时换代,旧的那些发出时不再计数 */
    private int acksPending;
    private long ackEpoch;
    /** 见过多帧同时在途 = 这个 Chromium 不认 maxFramesInFlight,推迟 ack 时会丢帧 */
    private boolean lossyChromium;
    /** 这一阵变化里推迟过 ack(旧版 Chromium 下最后一帧可能被丢) */
    private boolean burstDeferred;
    /** 最后一次收到推流帧的时刻(单调时钟,不含补拍) */
    private long lastFrameAt;
    private long unhealthySince;
    private boolean captureInFlight;
    private boolean refreshAgain;
    /**
     * 补拍连续失败次数。连接还在、推流却停了、补拍也拍不到(渲染进程崩了、标签页被藏到后台)时,
     * 只有它能说明「手里这张已经不是现在了」—— 光看连接,看门狗会一直以为一切正常。
     */
    private int captureFailures;
    private ScheduledFuture<?> refreshTask;
    private ScheduledFuture<?> watchdogTask;
    private ScheduledFuture<?> stopTask;

    /** 给状态接口看的镜像:worker 写、任意线程读 */
    private volatile boolean live;
    private volatile long lastPublishedWallClock;

    public BrowserScreencast(ScreencastDriver driver, Options options)
    {
        this.driver = driver;
        this.options = options;
        this.worker = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "cloudbox-screencast");
            thread.setDaemon(true);
            return thread;
        });
        // 取消的定时任务立刻出队:停播宽限、补拍这些会被频繁重排,不清掉会在队列里越堆越多
        this.worker.setRemoveOnCancelPolicy(true);
        this.worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    // ================================================================ 观看者

    /**
     * 加入观看。第一个观看者会触发开播,并同步等它成功 —— 浏览器不在线就当场抛错(接口回 503),
     * 面板据此退回轮询,而不是挂着一条永远没有画面的连接。
     *
     * @throws ServiceException 服务正在停止、观看人数已满,或开播失败
     */
    public Viewer join()
    {
        long joinedEpoch;
        synchronized (lock)
        {
            if (closed)
            {
                throw new ServiceException("实时画面服务正在停止");
            }
            if (viewers >= options.maxViewers())
            {
                throw new ServiceException("实时画面观看人数已满(上限 " + options.maxViewers()
                        + "),请先关掉别处打开的云电脑面板");
            }
            viewers++;
            joinedEpoch = epoch;
        }
        try
        {
            Future<?> ready = worker.submit(() -> {
                ensureStreaming();
                return null;
            });
            ready.get(options.startTimeoutMs(), TimeUnit.MILLISECONDS);
        }
        catch (ExecutionException e)
        {
            leave();
            Throwable cause = e.getCause();
            throw cause instanceof ServiceException serviceException
                    ? serviceException
                    : new ServiceException("实时画面开播失败: " + describe(cause));
        }
        catch (TimeoutException e)
        {
            leave();
            throw new ServiceException("实时画面开播超时(" + options.startTimeoutMs() + "ms 浏览器未应答)");
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            leave();
            throw new ServiceException("实时画面开播被中断");
        }
        catch (RejectedExecutionException e)
        {
            leave();
            throw new ServiceException("实时画面服务正在停止");
        }
        return new Viewer(joinedEpoch);
    }

    private void leave()
    {
        boolean idle;
        synchronized (lock)
        {
            viewers = Math.max(0, viewers - 1);
            idle = viewers == 0;
            lock.notifyAll();
        }
        if (idle)
        {
            submit(this::scheduleStop);
        }
    }

    private int viewerCount()
    {
        synchronized (lock)
        {
            return viewers;
        }
    }

    private boolean hasFrame()
    {
        synchronized (lock)
        {
            return latest != null;
        }
    }

    /**
     * 一个观看者(一条 HTTP 流)。用完必须 close —— 最后一个 close 掉,screencast 才会停。
     */
    public final class Viewer implements AutoCloseable
    {
        private final long joinedEpoch;
        private final AtomicBoolean released = new AtomicBoolean();

        private Viewer(long joinedEpoch)
        {
            this.joinedEpoch = joinedEpoch;
        }

        /**
         * 往 {@code out} 写 MJPEG,直到服务停止或观看者被放走(浏览器离线太久)才返回。
         *
         * @throws IOException 对方断开(关面板、切档、网络断了)—— 由调用方 close 收场
         */
        public void pumpTo(OutputStream out) throws IOException, InterruptedException
        {
            MjpegWriter.writeHead(out);
            out.flush();
            long sent = -1;
            while (true)
            {
                Frame frame = next(sent);
                if (frame == null)
                {
                    return;
                }
                MjpegWriter.writeFrame(out, frame.jpeg());
                out.flush();
                sent = frame.seq();
            }
        }

        /**
         * 等一帧比 {@code afterSeq} 新的。等过一个半保活间隔还没有,就把手里那张原样再给一遍 ——
         * 保活补帧本该由 worker 发,这里是 worker 被卡住(比如补拍迟迟不返回)时的兜底:
         * 链路上的空闲超时不认理由,不写字节就会被掐。
         *
         * @return 要写的帧;服务停止或被放走时为 null
         */
        Frame next(long afterSeq) throws InterruptedException
        {
            long deadline = System.currentTimeMillis() + options.viewerMaxWaitMs();
            synchronized (lock)
            {
                while (true)
                {
                    if (closed || epoch != joinedEpoch || released.get())
                    {
                        return null;
                    }
                    if (latest != null && latest.seq() > afterSeq)
                    {
                        return latest;
                    }
                    long remaining = deadline - System.currentTimeMillis();
                    if (remaining <= 0)
                    {
                        if (latest != null)
                        {
                            return latest;
                        }
                        // 一张都还没有:写不出东西,接着等(开播后一直没画面由看门狗放人)
                        deadline = System.currentTimeMillis() + options.viewerMaxWaitMs();
                        continue;
                    }
                    lock.wait(remaining);
                }
            }
        }

        @Override
        public void close()
        {
            if (released.compareAndSet(false, true))
            {
                leave();
            }
        }
    }

    /** 一帧画面。seq 全进程单调递增(补拍、保活重发也占号),观看者靠它判断「有没有新的」 */
    record Frame(long seq, byte[] jpeg, long at)
    {
    }

    // ================================================================ 开播 / 停播(worker)

    private void ensureStreaming()
    {
        cancel(stopTask);
        stopTask = null;
        if (!healthy())
        {
            restart();
            return;
        }
        if (!hasFrame())
        {
            // 在播但手里没有画面(刚放走过一批观看者):马上补拍一张,并从现在起重新计时
            awaitingFrameSince = now();
            scheduleRefresh(0);
        }
    }

    private boolean healthy()
    {
        return running && driver.isConnected() && driver.connectionGeneration() == runningGeneration;
    }

    /** (重新)开播。失败抛异常、状态保持「没在播」,由看门狗接着重试 */
    private void restart()
    {
        if (subscription == null)
        {
            subscription = driver.onFrame(params -> submit(() -> onFrame(params)));
        }
        if (running)
        {
            // 通常是连接换过了,那一路已随旧连接作废;还在同一条连接上的话先停掉,免得 already active
            driver.stop(runningGeneration);
        }
        running = false;
        live = false;
        long generation = driver.start(options.width(), options.height(), options.quality());
        running = true;
        live = true;
        runningGeneration = generation;
        awaitingFrameSince = now();
        unhealthySince = 0;
        captureFailures = 0;
        lastAckDueAt = NO_ACK_YET;
        acksPending = 0;
        ackEpoch++;
        burstDeferred = false;
        if (watchdogTask == null)
        {
            watchdogTask = worker.scheduleWithFixedDelay(this::watchdog,
                    options.watchdogMs(), options.watchdogMs(), TimeUnit.MILLISECONDS);
        }
        // 静止的页面开播后不一定马上来第一帧:到点还没来就补拍一张,观看者不至于对着空白干等
        scheduleRefresh(options.settleMs());
        log.info("实时流开播 generation={} {}x{} q={} maxFps={}", generation, options.width(),
                options.height(), options.quality(), options.maxFps());
    }

    private void scheduleStop()
    {
        if (viewerCount() > 0 || closedNow())
        {
            return;
        }
        cancel(stopTask);
        stopTask = worker.schedule(this::stopIfIdle, options.stopGraceMs(), TimeUnit.MILLISECONDS);
    }

    private void stopIfIdle()
    {
        stopTask = null;
        if (viewerCount() > 0)
        {
            return;
        }
        boolean wasRunning = running;
        halt();
        if (wasRunning)
        {
            log.info("实时流已停:没有观看者了");
        }
    }

    /** 停播并撤掉全部定时任务 */
    private void halt()
    {
        cancel(refreshTask);
        refreshTask = null;
        cancel(watchdogTask);
        watchdogTask = null;
        if (running)
        {
            try
            {
                driver.stop(runningGeneration);
            }
            catch (RuntimeException e)
            {
                log.debug("停播失败(可忽略): {}", e.getMessage());
            }
        }
        running = false;
        live = false;
        ackEpoch++;
        acksPending = 0;
        lastAckDueAt = NO_ACK_YET;
        burstDeferred = false;
        unhealthySince = 0;
        captureFailures = 0;
        refreshAgain = false;
        synchronized (lock)
        {
            // 下次开播重新取图:几分钟前的画面不能当成「当前」发给新来的人
            latest = null;
        }
    }

    // ================================================================ 帧(worker)

    private void onFrame(JSONObject params)
    {
        Integer sessionId = params.getInteger("sessionId");
        if (sessionId != null)
        {
            // 每帧都 ack,哪怕这帧最后不用:不 ack,Chromium 就不推下一帧
            scheduleAck(sessionId);
        }
        if (!running)
        {
            return;
        }
        String data = params.getString("data");
        if (data == null || data.isEmpty())
        {
            return;
        }
        byte[] jpeg;
        try
        {
            jpeg = Base64.getDecoder().decode(data);
        }
        catch (IllegalArgumentException e)
        {
            log.debug("忽略无法解码的推流帧: {}", e.getMessage());
            return;
        }
        lastFrameAt = now();
        captureFailures = 0;
        publish(jpeg);
        scheduleRefresh(lossyChromium && burstDeferred ? options.settleMs() : options.keepAliveMs());
    }

    private void scheduleAck(int sessionId)
    {
        if (acksPending > 0 && !lossyChromium)
        {
            // 上一帧的 ack 还没发,下一帧已经到了:这个 Chromium 不认 maxFramesInFlight
            lossyChromium = true;
            log.info("Chromium 不支持 maxFramesInFlight/sendLastFrame(旧版),"
                    + "限帧时可能丢最后一帧,改为每阵变化结束后补拍收尾");
        }
        long now = now();
        long due = lastAckDueAt == NO_ACK_YET
                ? now
                : Math.max(now, lastAckDueAt + options.minFrameIntervalMs());
        lastAckDueAt = due;
        if (due <= now)
        {
            driver.ack(sessionId);
            return;
        }
        burstDeferred = true;
        acksPending++;
        long scheduledIn = ackEpoch;
        worker.schedule(() -> {
            if (scheduledIn == ackEpoch && acksPending > 0)
            {
                acksPending--;
            }
            driver.ack(sessionId);
        }, due - now, TimeUnit.MILLISECONDS);
    }

    private void publish(byte[] jpeg)
    {
        long wallClock = System.currentTimeMillis();
        synchronized (lock)
        {
            latest = new Frame(++frameSeq, jpeg, wallClock);
            lock.notifyAll();
        }
        lastPublishedWallClock = wallClock;
    }

    /** 补拍失败时把手里那张换个序号再发一遍:保活不能因为拍不到就断 */
    private void republish()
    {
        synchronized (lock)
        {
            if (latest == null)
            {
                return;
            }
            latest = new Frame(++frameSeq, latest.jpeg(), latest.at());
            lock.notifyAll();
        }
    }

    private void scheduleRefresh(long delayMs)
    {
        cancel(refreshTask);
        refreshTask = worker.schedule(this::refresh, Math.max(0, delayMs), TimeUnit.MILLISECONDS);
    }

    /**
     * 现拍一张。三种场合共用:静止时保活、旧版 Chromium 一阵变化后收尾、开播后迟迟没帧时垫底。
     * 拍的是「此刻」,所以 screencast 万一静默停推,画面最迟一个保活间隔也会追上。
     */
    private void refresh()
    {
        refreshTask = null;
        if (!running || viewerCount() == 0)
        {
            return;
        }
        if (captureInFlight)
        {
            // 上一张还没回来:回来后马上再拍,别把这次(可能是收尾)吞掉
            refreshAgain = true;
            return;
        }
        burstDeferred = false;
        captureInFlight = true;
        long frameAtRequest = lastFrameAt;
        driver.capture(options.quality(), options.captureTimeoutMs())
                .whenCompleteAsync((jpeg, error) -> onCaptured(frameAtRequest, jpeg, error), worker);
    }

    private void onCaptured(long frameAtRequest, byte[] jpeg, Throwable error)
    {
        captureInFlight = false;
        if (!running)
        {
            return;
        }
        if (error == null && jpeg != null && jpeg.length > 0)
        {
            captureFailures = 0;
            // 拍的途中推流帧先到了:那一帧更新(补拍反映的是请求那一刻),丢掉这张,免得画面倒退
            if (lastFrameAt == frameAtRequest)
            {
                publish(jpeg);
            }
        }
        else
        {
            captureFailures++;
            log.debug("实时流补拍失败(连续 {} 次): {}", captureFailures,
                    error == null ? "空图" : describe(error));
            republish();
        }
        if (refreshAgain)
        {
            refreshAgain = false;
            scheduleRefresh(0);
        }
        else if (refreshTask == null)
        {
            scheduleRefresh(options.keepAliveMs());
        }
    }

    // ================================================================ 看门狗(worker)

    private void watchdog()
    {
        if (viewerCount() == 0)
        {
            // 停播由 stopTask 负责;宽限期内没人,不去重连
            return;
        }
        if (!healthy())
        {
            try
            {
                restart();
                log.info("实时流已在新连接上恢复");
            }
            catch (RuntimeException e)
            {
                unhealthy("重新开播失败: " + describe(e));
            }
            return;
        }
        if (!hasFrame() && now() - awaitingFrameSince > options.failGraceMs())
        {
            unhealthy("开播后一直没有画面");
            return;
        }
        if (captureFailures >= 2)
        {
            // 推流停了、补拍也拍不到:手里那张已经不是「现在」了,继续当直播放就是骗人
            unhealthy("补拍连续 " + captureFailures + " 次失败");
            return;
        }
        unhealthySince = 0;
    }

    private void unhealthy(String reason)
    {
        long now = now();
        if (unhealthySince == 0)
        {
            unhealthySince = now;
            log.info("实时流异常,{}ms 内恢复不了就让观看者退回轮询: {}", options.failGraceMs(), reason);
            return;
        }
        if (now - unhealthySince < options.failGraceMs())
        {
            return;
        }
        unhealthySince = 0;
        int count;
        synchronized (lock)
        {
            count = viewers;
            epoch++;
            latest = null;
            lock.notifyAll();
        }
        log.warn("实时流 {}ms 未恢复,放走 {} 个观看者(面板会退回轮询): {}", options.failGraceMs(), count, reason);
    }

    // ================================================================ 状态 / 生命周期

    /** 给 {@code /live/state} 看的摘要 */
    public Map<String, Object> describe()
    {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("viewers", viewerCount());
        out.put("live", live);
        out.put("maxFps", options.maxFps());
        long at = lastPublishedWallClock;
        if (at > 0)
        {
            out.put("lastFrameAgoMs", Math.max(0, System.currentTimeMillis() - at));
        }
        return out;
    }

    @Override
    public void start()
    {
        // 开播按需,随第一个观看者;这里只登记「已启动」,让容器停机时记得调 stop
        synchronized (lock)
        {
            started = true;
        }
    }

    @Override
    public boolean isRunning()
    {
        synchronized (lock)
        {
            return started && !closed;
        }
    }

    /** 比 Web 服务器的优雅停机(DEFAULT_PHASE - 1024)先停:否则停机要干等流连接超时 */
    @Override
    public int getPhase()
    {
        return SmartLifecycle.DEFAULT_PHASE;
    }

    @Override
    public void stop()
    {
        close();
    }

    @Override
    public void close()
    {
        synchronized (lock)
        {
            if (closed)
            {
                return;
            }
            closed = true;
            // 叫醒所有观看者:它们看到 closed 就收尾,请求线程随之归还
            lock.notifyAll();
        }
        try
        {
            worker.submit(() -> {
                halt();
                closeSubscription();
            }).get(5, TimeUnit.SECONDS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        catch (Exception e)
        {
            log.debug("实时流停机收尾未完成: {}", e.getMessage());
        }
        worker.shutdownNow();
    }

    private void closeSubscription()
    {
        if (subscription == null)
        {
            return;
        }
        try
        {
            subscription.close();
        }
        catch (Exception e)
        {
            log.debug("退订推流帧失败: {}", e.getMessage());
        }
        subscription = null;
    }

    private boolean closedNow()
    {
        synchronized (lock)
        {
            return closed;
        }
    }

    private void submit(Runnable task)
    {
        try
        {
            worker.execute(task);
        }
        catch (RejectedExecutionException ignored)
        {
            // 正在停机:后续一律不再处理
        }
    }

    private static void cancel(ScheduledFuture<?> task)
    {
        if (task != null)
        {
            task.cancel(false);
        }
    }

    private static long now()
    {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
    }

    private static String describe(Throwable error)
    {
        Throwable cursor = error;
        while (cursor.getCause() != null && cursor.getCause() != cursor)
        {
            cursor = cursor.getCause();
        }
        String message = cursor.getMessage();
        return message == null || message.isBlank() ? cursor.getClass().getSimpleName() : message;
    }

    /**
     * 流的参数。
     *
     * @param width            画面最大宽(取视口)
     * @param height           画面最大高(取视口)
     * @param quality          JPEG 质量
     * @param maxFps           推帧上限,≤0 不限
     * @param maxViewers       同时观看上限
     * @param keepAliveMs      静止时多久补发一帧
     * @param captureTimeoutMs 补拍等多久;须明显小于保活间隔,补拍卡住时保活不能跟着停
     * @param startTimeoutMs   加入观看时等开播多久
     * @param stopGraceMs      最后一个观看者走后多久停播
     * @param failGraceMs      浏览器连不上/一直没画面多久后放走观看者
     * @param settleMs         一阵变化结束后多久补拍收尾(也用作开播后等第一帧的时限)
     * @param watchdogMs       看门狗间隔
     */
    public record Options(int width, int height, int quality, int maxFps, int maxViewers,
                          long keepAliveMs, long captureTimeoutMs, long startTimeoutMs,
                          long stopGraceMs, long failGraceMs, long settleMs, long watchdogMs)
    {
        public static Options from(CloudboxProperties props)
        {
            CloudboxProperties.Browser browser = props.getBrowser();
            CloudboxProperties.Live live = props.getLive();
            long keepAlive = Math.max(1, live.getStreamKeepAliveSeconds()) * 1000L;
            return new Options(
                    browser.getViewportWidth(),
                    browser.getViewportHeight(),
                    Math.max(1, Math.min(100, live.getStreamQuality())),
                    live.getStreamMaxFps(),
                    Math.max(1, live.getStreamMaxViewers()),
                    keepAlive,
                    Math.max(1000L, Math.min(browser.getActionTimeoutMs(), keepAlive / 2)),
                    // 最坏情况:读页面列表 + 建 WebSocket 各一次连接超时,再加一次 CDP 往返
                    browser.getConnectTimeoutMs() * 2 + browser.getActionTimeoutMs(),
                    2000L,
                    5000L,
                    300L,
                    1000L);
        }

        long minFrameIntervalMs()
        {
            return maxFps <= 0 ? 0 : 1000L / maxFps;
        }

        long viewerMaxWaitMs()
        {
            return keepAliveMs + keepAliveMs / 2;
        }
    }
}
