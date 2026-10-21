package com.ruoyi.cloudbox.live;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import com.alibaba.fastjson2.JSONObject;

/**
 * {@link BrowserScreencast} 对浏览器的全部依赖收成这一个接口:生产实现走 CDP
 * ({@link CdpScreencastDriver}),单测换成假的 —— 不起 Chromium 也能把开播、停播、ack、
 * 重连这些时序钉住。
 */
public interface ScreencastDriver
{
    /** 当前连接代号;重连(哪怕连回同一个 target)后变化,旧连接上开的 screencast 随之作废 */
    long connectionGeneration();

    boolean isConnected();

    /**
     * 订阅推流帧,返回退订句柄。回调拿到 {@code Page.screencastFrame} 的 params
     * ({@code data} 为 base64 JPEG,{@code sessionId} 用来 ack),跑在 CDP 监听线程上,
     * 只许转交、不许阻塞。
     */
    AutoCloseable onFrame(Consumer<JSONObject> handler);

    /**
     * 必要时建连并重设视口,然后开播。阻塞到浏览器应答;连不上或开播失败抛异常。
     *
     * @return 开播所在的连接代号
     */
    long start(int maxWidth, int maxHeight, int quality);

    /** 停播。只动开播时那条连接:连接已经换过的话,那一路早随旧连接没了,不为停播去重连 */
    void stop(long generation);

    /** ack 一帧:不建连、不等响应 */
    void ack(int sessionId);

    /** 现拍一张 JPEG(补帧/保活用):不建连;future 可能在 CDP 监听线程上完成 */
    CompletableFuture<byte[]> capture(int quality, long timeoutMs);
}
