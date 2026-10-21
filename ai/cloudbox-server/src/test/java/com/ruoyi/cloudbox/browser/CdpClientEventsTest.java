package com.ruoyi.cloudbox.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;

/**
 * CDP 客户端里实时流依赖的那部分:持续订阅、不建连的异步发送、连接代号。
 *
 * <p>不连 Chromium:直接往 {@code dispatch} 喂协议消息,看订阅方拿到了什么。
 */
class CdpClientEventsTest
{
    /** 一个永远连不上的地址:真要去建连,测试会卡满连接超时,而不是立刻返回 */
    private final CdpClient cdp = new CdpClient("http://10.255.255.1:9222", 5000);

    @AfterEach
    void close()
    {
        cdp.close();
    }

    private static String event(String method, String paramsJson)
    {
        return "{\"method\":\"" + method + "\",\"params\":" + paramsJson + "}";
    }

    @Test
    void subscriberReceivesEveryEventUntilItUnsubscribes() throws Exception
    {
        List<Integer> sessions = new CopyOnWriteArrayList<>();
        AutoCloseable handle = cdp.subscribe("Page.screencastFrame",
                params -> sessions.add(params.getInteger("sessionId")));

        cdp.dispatch(event("Page.screencastFrame", "{\"sessionId\":1,\"data\":\"AA==\"}"));
        cdp.dispatch(event("Page.screencastFrame", "{\"sessionId\":2,\"data\":\"AA==\"}"));
        handle.close();
        cdp.dispatch(event("Page.screencastFrame", "{\"sessionId\":3,\"data\":\"AA==\"}"));

        assertEquals(List.of(1, 2), sessions, "订阅是持续的(不像 awaitEvent 只收一次),退订后不再收");
    }

    @Test
    void subscribersOnlySeeTheirOwnMethodAndNeverResponses()
    {
        List<String> seen = new CopyOnWriteArrayList<>();
        cdp.subscribe("Page.screencastFrame", params -> seen.add("frame"));

        cdp.dispatch(event("Page.loadEventFired", "{\"timestamp\":1}"));
        // 命令的响应带 id、不带 method:绝不能被当成事件派给订阅方
        cdp.dispatch("{\"id\":7,\"result\":{\"data\":\"AA==\"}}");

        assertTrue(seen.isEmpty(), "只派发订阅的那类事件: " + seen);
    }

    @Test
    void failingSubscriberDoesNotStarveTheOthers()
    {
        List<Integer> sessions = new CopyOnWriteArrayList<>();
        cdp.subscribe("Page.screencastFrame", params -> {
            throw new IllegalStateException("订阅方自己的 bug");
        });
        cdp.subscribe("Page.screencastFrame", params -> sessions.add(params.getInteger("sessionId")));

        cdp.dispatch(event("Page.screencastFrame", "{\"sessionId\":9}"));

        assertEquals(List.of(9), sessions, "一个订阅方抛错,不能让后面的订阅方漏掉这一帧");
    }

    @Test
    void sendAsyncIfConnectedFailsFastInsteadOfConnecting()
    {
        long started = System.nanoTime();
        CompletableFuture<JSONObject> ack =
                cdp.sendAsyncIfConnected("Page.screencastFrameAck", new JSONObject(), 5000);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertTrue(ack.isCompletedExceptionally(), "没有连接时直接失败");
        assertTrue(elapsedMs < 1000, "不能为一个 ack 去建连(那要等满连接超时): " + elapsedMs + "ms");
        ExecutionException error = assertThrows(ExecutionException.class, ack::get);
        assertTrue(error.getCause() instanceof ServiceException);
    }

    @Test
    void connectionGenerationIsZeroBeforeTheFirstConnection()
    {
        assertEquals(0, cdp.getConnectionGeneration());
    }
}
