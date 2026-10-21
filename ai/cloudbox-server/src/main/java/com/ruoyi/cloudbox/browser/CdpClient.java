package com.ruoyi.cloudbox.browser;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;

/**
 * Chrome DevTools Protocol 的最小客户端(只用 JDK 自带 API,零第三方依赖)。
 *
 * <p><b>为什么自己写而不是引 CDP 库</b>:仓库对新增依赖很克制,而这里需要的只是
 * 「一页一条 WebSocket + JSON-RPC 风格请求/事件」——{@code java.net.http.WebSocket}
 * (Java 11+)刚好够用。代价是必须自己处理分帧、请求-响应配对与事件等待。
 *
 * <p><b>目标页面策略</b>:优先复用 Chromium 里已存在的第一个 {@code page} target;
 * 没有就 {@code PUT /json/new} 开一个。tab 被外部关掉时 WebSocket 会关闭,
 * 下一次调用自动重连并重新选页 —— 不缓存失效的 target。
 *
 * <p><b>线程模型</b>:{@code WebSocket.Listener} 的回调在 JDK 的 HTTP 客户端线程上,
 * 只做解析与派发,不做阻塞等待;所有 {@code send} 都是「登记 future → 发送 →
 * 带超时 get」,因此调用方线程阻塞、监听线程永不阻塞。{@link #subscribe} 的回调
 * 也跑在监听线程上,同样不许阻塞。
 */
public final class CdpClient implements AutoCloseable
{
    private static final Logger log = LoggerFactory.getLogger(CdpClient.class);

    private final String httpBase;
    private final HttpClient http;
    private final long connectTimeoutMs;

    private final AtomicLong seq = new AtomicLong();
    private final Map<Long, CompletableFuture<JSONObject>> pending = new ConcurrentHashMap<>();
    private final Map<String, CopyOnWriteArrayList<CompletableFuture<JSONObject>>> waiters =
            new ConcurrentHashMap<>();
    /**
     * 持续订阅(如 screencast 的每一帧)。与 {@link #waiters} 分开:一次性等待在连接断开时
     * 要整体失败,订阅则挂在客户端上、跨重连保留 —— 重连后浏览器侧要重建什么由订阅方自己决定。
     */
    private final Map<String, CopyOnWriteArrayList<Consumer<JSONObject>>> subscribers =
            new ConcurrentHashMap<>();
    /**
     * 连接代号,每建好一条新连接 +1。
     *
     * <p>重连之后浏览器侧的会话状态(Page.enable、视口覆盖、screencast)全部作废,
     * 哪怕连回的是同一个 target —— 所以「换没换连接」要看代号,不能只比 targetId。
     */
    private final AtomicLong generation = new AtomicLong();

    private final Object connectLock = new Object();
    /**
     * 发送锁。
     *
     * <p><b>必须串行发送</b>:JDK 的 {@link WebSocket} 在上一帧还没写完时再调
     * {@code sendText} 会抛 {@code IllegalStateException: Send pending} —— 它不排队。
     * 面板每 2 秒取一帧、每 5 秒取状态、用户还在点鼠标,三个线程同时发就会撞上,
     * 表现是「键盘鼠标偶尔完全没反应」,而 CDP 本身完全正常。实时流每帧一个
     * {@code Page.screencastFrameAck},同样走这把锁(见 {@link #sendAsyncIfConnected})。
     *
     * <p>只锁「发送完成」这一段,不锁等待响应 —— 截图响应有上百 KB,
     * 把等待也锁进来的话,一次截图会把所有点击堵在后面。
     */
    private final Object sendLock = new Object();
    private volatile WebSocket ws;
    private volatile String targetId;

    public CdpClient(String cdpUrl, long connectTimeoutMs)
    {
        String base = cdpUrl == null ? "" : cdpUrl.trim();
        while (base.endsWith("/"))
        {
            base = base.substring(0, base.length() - 1);
        }
        this.httpBase = base;
        this.connectTimeoutMs = connectTimeoutMs;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    /** 当前是否已有可用连接(用于健康检查,不产生副作用) */
    public boolean isConnected()
    {
        WebSocket current = ws;
        return current != null && !current.isOutputClosed();
    }

    public String getTargetId()
    {
        return targetId;
    }

    /** 当前连接的代号(见 {@link #generation});还没连过时为 0 */
    public long getConnectionGeneration()
    {
        return generation.get();
    }

    /**
     * 发一条 CDP 命令并等响应。
     *
     * @throws ServiceException 连接失败、协议返回 error、或超时
     */
    public JSONObject send(String method, JSONObject params, long timeoutMs)
    {
        ensureConnected();
        WebSocket socket = ws;
        if (socket == null)
        {
            throw new ServiceException("Chromium 调试连接未建立");
        }
        long id = seq.incrementAndGet();
        JSONObject request = new JSONObject();
        request.put("id", id);
        request.put("method", method);
        request.put("params", params == null ? new JSONObject() : params);

        CompletableFuture<JSONObject> future = new CompletableFuture<>();
        pending.put(id, future);
        try
        {
            synchronized (sendLock)
            {
                socket.sendText(request.toJSONString(), true).get(Math.min(timeoutMs, 10_000L),
                        TimeUnit.MILLISECONDS);
            }
            JSONObject response = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            JSONObject error = response.getJSONObject("error");
            if (error != null)
            {
                throw new ServiceException("CDP " + method + " 失败: " + error.getString("message"));
            }
            return response.getJSONObject("result");
        }
        catch (ServiceException e)
        {
            throw e;
        }
        catch (TimeoutException e)
        {
            throw new ServiceException("CDP " + method + " 超时(" + timeoutMs + "ms 未返回)");
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new ServiceException("CDP " + method + " 被中断");
        }
        catch (ExecutionException e)
        {
            throw new ServiceException("CDP " + method + " 发送失败: " + rootMessage(e));
        }
        catch (RuntimeException e)
        {
            throw new ServiceException("CDP " + method + " 失败: " + rootMessage(e));
        }
        finally
        {
            pending.remove(id);
        }
    }

    /**
     * 等一个 CDP 事件(如 {@code Page.loadEventFired})。
     *
     * <p>必须在触发动作<b>之前</b>登记,否则快页面的事件会在登记前就发完,白等到超时。
     * 超时时 future 以 {@link TimeoutException} 异常完成,由调用方决定是否容忍
     * (导航场景下「事件没来」不等于失败,页面可能只是还在加载)。
     */
    public CompletableFuture<JSONObject> awaitEvent(String method, long timeoutMs)
    {
        ensureConnected();
        CompletableFuture<JSONObject> future = new CompletableFuture<>();
        waiters.computeIfAbsent(method, k -> new CopyOnWriteArrayList<>()).add(future);
        future.orTimeout(timeoutMs, TimeUnit.MILLISECONDS);
        future.whenComplete((result, error) -> {
            CopyOnWriteArrayList<CompletableFuture<JSONObject>> list = waiters.get(method);
            if (list != null)
            {
                list.remove(future);
            }
        });
        return future;
    }

    /**
     * 持续订阅一类 CDP 事件(如 {@code Page.screencastFrame}),直到返回的句柄 close。
     *
     * <p>回调拿到事件的 {@code params}(多个订阅方共用同一个对象,只读),跑在 WebSocket
     * 监听线程上:只能做转交(丢进自己的线程),<b>不能阻塞,更不能在里面调 {@link #send}</b> ——
     * send 要等的响应正是由这个线程投递的,在这里等就是自己等自己,直到超时。
     *
     * <p>订阅跨重连保留,但重连后浏览器侧的状态(screencast 等)不会自己恢复,
     * 订阅方要看 {@link #getConnectionGeneration()} 自己重建。
     */
    public AutoCloseable subscribe(String method, Consumer<JSONObject> handler)
    {
        CopyOnWriteArrayList<Consumer<JSONObject>> list =
                subscribers.computeIfAbsent(method, k -> new CopyOnWriteArrayList<>());
        list.add(handler);
        return () -> list.remove(handler);
    }

    /**
     * 在<b>当前</b>连接上发一条命令,不在调用线程上等响应。
     *
     * <p>给实时流用:{@code Page.screencastFrameAck} 不关心响应,也不能为它把推帧线程堵住;
     * 后台补帧同理。<b>不建连</b>:连接断了的话,这条命令所属的那一路 screencast 已随旧连接
     * 作废,为它重连没有意义 —— 重连与重新开播由调用方统一决定。
     *
     * <p>发送本身仍走 {@link #sendLock}:ack 与工具命令、截图请求并发,不串行同样会撞上
     * {@code Send pending}。只锁「把这一帧写出去」,响应异步回来。
     *
     * <p>返回的 future 可能在 CDP 监听线程上完成,后续处理请用 {@code *Async} 切到自己的线程。
     */
    public CompletableFuture<JSONObject> sendAsyncIfConnected(String method, JSONObject params, long timeoutMs)
    {
        CompletableFuture<JSONObject> result = new CompletableFuture<>();
        WebSocket socket = ws;
        if (socket == null || socket.isOutputClosed())
        {
            result.completeExceptionally(new ServiceException("Chromium 调试连接未建立"));
            return result;
        }
        long id = seq.incrementAndGet();
        JSONObject request = new JSONObject();
        request.put("id", id);
        request.put("method", method);
        request.put("params", params == null ? new JSONObject() : params);

        CompletableFuture<JSONObject> response = new CompletableFuture<>();
        pending.put(id, response);
        try
        {
            synchronized (sendLock)
            {
                socket.sendText(request.toJSONString(), true).get(Math.min(timeoutMs, 10_000L),
                        TimeUnit.MILLISECONDS);
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            pending.remove(id);
            result.completeExceptionally(new ServiceException("CDP " + method + " 被中断"));
            return result;
        }
        catch (Exception e)
        {
            pending.remove(id);
            result.completeExceptionally(new ServiceException("CDP " + method + " 发送失败: " + rootMessage(e)));
            return result;
        }
        response.orTimeout(timeoutMs, TimeUnit.MILLISECONDS).whenComplete((message, error) -> {
            pending.remove(id);
            if (error != null)
            {
                result.completeExceptionally(error instanceof TimeoutException
                        ? new ServiceException("CDP " + method + " 超时(" + timeoutMs + "ms 未返回)")
                        : new ServiceException("CDP " + method + " 失败: " + rootMessage(error)));
                return;
            }
            JSONObject failure = message.getJSONObject("error");
            if (failure != null)
            {
                result.completeExceptionally(
                        new ServiceException("CDP " + method + " 失败: " + failure.getString("message")));
                return;
            }
            JSONObject payload = message.getJSONObject("result");
            result.complete(payload == null ? new JSONObject() : payload);
        });
        return result;
    }

    /**
     * 在页面里跑一段 JS 并取回值({@code returnByValue})。
     *
     * <p>页面抛异常时转成 {@link ServiceException},把异常描述带给模型 ——
     * 一个 selector 写错引发的 TypeError 比「调用失败」有用得多。
     */
    public Object evaluate(String expression, long timeoutMs)
    {
        JSONObject params = new JSONObject();
        params.put("expression", expression);
        params.put("returnByValue", true);
        params.put("awaitPromise", true);
        JSONObject result = send("Runtime.evaluate", params, timeoutMs);
        JSONObject exception = result.getJSONObject("exceptionDetails");
        if (exception != null)
        {
            JSONObject detail = exception.getJSONObject("exception");
            String description = detail == null ? null : detail.getString("description");
            String text = description != null ? description : exception.getString("text");
            throw new ServiceException("页面脚本执行失败: " + text);
        }
        JSONObject remote = result.getJSONObject("result");
        return remote == null ? null : remote.get("value");
    }

    /** 取浏览器版本信息(健康检查用) */
    public JSONObject version()
    {
        return JSON.parseObject(httpGet("/json/version"));
    }

    private void ensureConnected()
    {
        WebSocket current = ws;
        if (current != null && !current.isOutputClosed())
        {
            return;
        }
        synchronized (connectLock)
        {
            if (ws != null && !ws.isOutputClosed())
            {
                return;
            }
            JSONObject target = resolveTarget();
            String url = target.getString("webSocketDebuggerUrl");
            if (url == null || url.isBlank())
            {
                throw new ServiceException("Chromium 页面 target 没有调试地址,无法连接");
            }
            try
            {
                WebSocket socket = http.newWebSocketBuilder()
                        .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                        .buildAsync(URI.create(url), new Listener())
                        .get(connectTimeoutMs, TimeUnit.MILLISECONDS);
                this.ws = socket;
                this.targetId = target.getString("id");
                long connection = generation.incrementAndGet();
                log.info("已连接 Chromium 页面 target={} title={} generation={}",
                        targetId, target.getString("title"), connection);
            }
            catch (Exception e)
            {
                throw new ServiceException("连接 Chromium 调试端口失败(" + httpBase + "): " + rootMessage(e));
            }
        }
    }

    /** 选一个 page target;没有就新开一个空白页 */
    private JSONObject resolveTarget()
    {
        JSONArray targets = listTargets();
        for (int i = 0; i < targets.size(); i++)
        {
            JSONObject target = targets.getJSONObject(i);
            if ("page".equals(target.getString("type"))
                    && target.getString("webSocketDebuggerUrl") != null)
            {
                return target;
            }
        }
        JSONObject created = createTarget("about:blank");
        if (created == null || created.getString("webSocketDebuggerUrl") == null)
        {
            throw new ServiceException("Chromium 没有可用的页面,且新建页面失败");
        }
        return created;
    }

    private JSONArray listTargets()
    {
        try
        {
            return JSON.parseArray(httpGet("/json/list"));
        }
        catch (ServiceException e)
        {
            throw e;
        }
        catch (RuntimeException e)
        {
            throw new ServiceException("读取 Chromium 页面列表失败: " + rootMessage(e));
        }
    }

    private JSONObject createTarget(String url)
    {
        String path = "/json/new?" + URLEncoder.encode(url, StandardCharsets.UTF_8);
        return JSON.parseObject(httpRequest("PUT", path));
    }

    private String httpGet(String path)
    {
        return httpRequest("GET", path);
    }

    private String httpRequest(String method, String path)
    {
        try
        {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(httpBase + path))
                    .timeout(Duration.ofMillis(connectTimeoutMs))
                    .header("Accept", "application/json");
            if ("PUT".equals(method))
            {
                // Chrome 对 /json/new 要求 PUT(旧版本 GET 也行,新版本 GET 会 405)
                builder.PUT(HttpRequest.BodyPublishers.noBody());
            }
            else
            {
                builder.GET();
            }
            HttpResponse<String> response = http.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() / 100 != 2)
            {
                throw new ServiceException("Chromium 调试端口返回 HTTP " + response.statusCode()
                        + "(" + path + ")");
            }
            return response.body();
        }
        catch (ServiceException e)
        {
            throw e;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new ServiceException("访问 Chromium 调试端口被中断");
        }
        catch (Exception e)
        {
            throw new ServiceException("无法访问 Chromium 调试端口 " + httpBase
                    + "(确认已用 --remote-debugging-port 启动): " + rootMessage(e));
        }
    }

    /** 包内可见:单测直接喂消息,不必起一个假的 Chromium */
    void dispatch(String text)
    {
        JSONObject message;
        try
        {
            message = JSON.parseObject(text);
        }
        catch (RuntimeException e)
        {
            log.warn("忽略无法解析的 CDP 消息: {}", abbreviate(text));
            return;
        }
        Long id = message.getLong("id");
        if (id != null)
        {
            CompletableFuture<JSONObject> future = pending.remove(id);
            if (future != null)
            {
                future.complete(message);
            }
            return;
        }
        String method = message.getString("method");
        if (method == null)
        {
            return;
        }
        CopyOnWriteArrayList<CompletableFuture<JSONObject>> list = waiters.get(method);
        if (list != null && !list.isEmpty())
        {
            for (CompletableFuture<JSONObject> future : new ArrayList<>(list))
            {
                future.complete(message);
            }
        }
        CopyOnWriteArrayList<Consumer<JSONObject>> handlers = subscribers.get(method);
        if (handlers == null || handlers.isEmpty())
        {
            return;
        }
        JSONObject params = message.getJSONObject("params");
        JSONObject payload = params == null ? new JSONObject() : params;
        for (Consumer<JSONObject> handler : handlers)
        {
            try
            {
                handler.accept(payload);
            }
            catch (RuntimeException e)
            {
                // 一个订阅方出错不能连累别的订阅方,更不能把监听线程带崩(那样整条连接都收不到消息了)
                log.warn("CDP 事件 {} 的订阅方处理失败: {}", method, rootMessage(e));
            }
        }
    }

    private void failAll(String reason)
    {
        for (Map.Entry<Long, CompletableFuture<JSONObject>> entry : pending.entrySet())
        {
            entry.getValue().completeExceptionally(new ServiceException(reason));
        }
        pending.clear();
        for (CopyOnWriteArrayList<CompletableFuture<JSONObject>> list : waiters.values())
        {
            for (CompletableFuture<JSONObject> future : list)
            {
                future.completeExceptionally(new ServiceException(reason));
            }
        }
        waiters.clear();
    }

    @Override
    public void close()
    {
        WebSocket current = ws;
        ws = null;
        if (current != null)
        {
            try
            {
                current.sendClose(WebSocket.NORMAL_CLOSURE, "bye")
                        .get(2, TimeUnit.SECONDS);
            }
            catch (Exception ignored)
            {
                current.abort();
            }
        }
        failAll("CDP 连接已关闭");
    }

    private final class Listener implements WebSocket.Listener
    {
        private final StringBuilder buffer = new StringBuilder();

        @Override
        public void onOpen(WebSocket webSocket)
        {
            // 默认实现只 request(1) 一次;这里显式声明需求并保持后续在 onText 里续订
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last)
        {
            buffer.append(data);
            if (last)
            {
                String message = buffer.toString();
                buffer.setLength(0);
                dispatch(message);
            }
            // 每次回调只保证投递一条,必须持续要下一帧,否则连接会静默停在这里
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason)
        {
            log.info("Chromium 调试连接关闭 status={} reason={}", statusCode, reason);
            if (ws == webSocket)
            {
                ws = null;
            }
            failAll("Chromium 调试连接已关闭");
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error)
        {
            log.warn("Chromium 调试连接异常: {}", rootMessage(error));
            if (ws == webSocket)
            {
                ws = null;
            }
            failAll("Chromium 调试连接异常: " + rootMessage(error));
        }
    }

    private static String abbreviate(String text)
    {
        if (text == null)
        {
            return "";
        }
        return text.length() <= 200 ? text : text.substring(0, 200) + "…";
    }

    static String rootMessage(Throwable error)
    {
        if (error == null)
        {
            return "未知错误";
        }
        Throwable cursor = error;
        while (cursor.getCause() != null && cursor.getCause() != cursor)
        {
            cursor = cursor.getCause();
        }
        String message = cursor.getMessage();
        return message == null || message.isBlank() ? cursor.getClass().getSimpleName() : message;
    }
}
