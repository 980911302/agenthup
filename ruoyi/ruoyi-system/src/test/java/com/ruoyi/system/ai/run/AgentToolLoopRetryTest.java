package com.ruoyi.system.ai.run;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.EOFException;
import java.net.SocketException;
import java.net.URI;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

/** 首包前断流的重试判定:连接类/上游 5xx 才重试,4xx 与业务异常不重试。 */
class AgentToolLoopRetryTest
{
    @Test
    void retriesConnectionEofAndUpstream5xx()
    {
        WebClientRequestException eof = new WebClientRequestException(
                new EOFException("EOF reached while reading"),
                HttpMethod.POST, URI.create("https://api.cline.bot/api/v1/chat/completions"), HttpHeaders.EMPTY);
        assertTrue(AgentToolLoop.isTransientModelError(eof));
        assertTrue(AgentToolLoop.isTransientModelError(new SocketException("Connection reset")));
        assertTrue(AgentToolLoop.isTransientModelError(WebClientResponseException.create(
                503, "Service Unavailable", HttpHeaders.EMPTY, new byte[0], null)));
    }

    @Test
    void doesNotRetryClientErrorsOrBusinessErrors()
    {
        assertFalse(AgentToolLoop.isTransientModelError(WebClientResponseException.create(
                400, "Bad Request", HttpHeaders.EMPTY, new byte[0], null)));
        assertFalse(AgentToolLoop.isTransientModelError(new IllegalStateException("工具循环超过最大迭代")));
        assertFalse(AgentToolLoop.isTransientModelError(null));
    }
}
