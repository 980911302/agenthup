package com.ruoyi.cloudbox.live;

import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.cloudbox.browser.BrowserSession;
import com.ruoyi.cloudbox.browser.CdpClient;
import com.ruoyi.common.exception.ServiceException;

/**
 * {@link ScreencastDriver} 的 CDP 实现:{@code Page.startScreencast} / {@code screencastFrameAck}。
 *
 * <p>所有命令都走 {@link CdpClient} 那把发送锁 —— JDK WebSocket 并发 {@code sendText}
 * 会抛 {@code Send pending},ack 每帧一个、与工具命令和截图同时发,不串行必撞。
 * ack 与补拍用 {@link CdpClient#sendAsyncIfConnected}:不建连、不在推帧线程上等响应。
 */
public final class CdpScreencastDriver implements ScreencastDriver
{
    private static final Logger log = LoggerFactory.getLogger(CdpScreencastDriver.class);

    /** 停播最多等这么久:停不掉也无妨(连接一断它自己就没了),不能拖住面板关流或进程停机 */
    private static final long STOP_WAIT_MS = 3000L;

    private final BrowserSession session;
    private final CdpClient cdp;
    private final long actionTimeoutMs;

    public CdpScreencastDriver(BrowserSession session, long actionTimeoutMs)
    {
        this.session = session;
        this.cdp = session.getCdp();
        this.actionTimeoutMs = actionTimeoutMs;
    }

    @Override
    public long connectionGeneration()
    {
        return cdp.getConnectionGeneration();
    }

    @Override
    public boolean isConnected()
    {
        return cdp.isConnected();
    }

    @Override
    public AutoCloseable onFrame(Consumer<JSONObject> handler)
    {
        return cdp.subscribe("Page.screencastFrame", handler);
    }

    @Override
    public long start(int maxWidth, int maxHeight, int quality)
    {
        // 建连 + Page.enable + 视口覆盖(换了连接才真的发):画面尺寸取自视口,没设好就开播,
        // 出来的是窗口大小的画面,面板的宽高比与点击换算一起错
        session.ensureReady();
        JSONObject params = new JSONObject();
        params.put("format", "jpeg");
        params.put("quality", quality);
        params.put("maxWidth", maxWidth);
        params.put("maxHeight", maxHeight);
        params.put("everyNthFrame", 1);
        // 新版 Chromium:最多 1 帧在途,在途时只留最新一帧、ack 一到立刻补发 —— 推迟 ack 就能限帧率,
        // 且不丢最后一帧。旧版不认这两个参数(CDP 对未知参数静默忽略),退回「在途满了直接丢帧」,
        // 由 BrowserScreencast 的收尾补拍兜底
        params.put("maxFramesInFlight", 1);
        params.put("sendLastFrame", true);
        try
        {
            cdp.send("Page.startScreencast", params, actionTimeoutMs);
        }
        catch (ServiceException e)
        {
            String message = e.getMessage();
            if (message == null || !message.contains("already active"))
            {
                throw e;
            }
            // 同一条连接上还开着上一路(上次没停成):先停再开,而不是当成开播失败
            cdp.send("Page.stopScreencast", new JSONObject(), actionTimeoutMs);
            cdp.send("Page.startScreencast", params, actionTimeoutMs);
        }
        return cdp.getConnectionGeneration();
    }

    @Override
    public void stop(long generation)
    {
        if (!cdp.isConnected() || cdp.getConnectionGeneration() != generation)
        {
            return;
        }
        try
        {
            cdp.sendAsyncIfConnected("Page.stopScreencast", new JSONObject(), STOP_WAIT_MS)
                    .get(STOP_WAIT_MS, TimeUnit.MILLISECONDS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        catch (Exception e)
        {
            log.debug("停播失败(可忽略,连接断开时它会自己结束): {}", e.getMessage());
        }
    }

    @Override
    public void ack(int sessionId)
    {
        JSONObject params = new JSONObject();
        params.put("sessionId", sessionId);
        cdp.sendAsyncIfConnected("Page.screencastFrameAck", params, actionTimeoutMs)
                .whenComplete((result, error) -> {
                    if (error != null)
                    {
                        log.debug("screencast ack 失败 sessionId={}: {}", sessionId, error.getMessage());
                    }
                });
    }

    @Override
    public CompletableFuture<byte[]> capture(int quality, long timeoutMs)
    {
        JSONObject params = new JSONObject();
        params.put("format", "jpeg");
        params.put("quality", quality);
        return cdp.sendAsyncIfConnected("Page.captureScreenshot", params, timeoutMs)
                .thenApply(result -> {
                    String data = result.getString("data");
                    if (data == null || data.isBlank())
                    {
                        throw new ServiceException("截图失败: Chromium 未返回图像数据");
                    }
                    return Base64.getDecoder().decode(data);
                });
    }
}
