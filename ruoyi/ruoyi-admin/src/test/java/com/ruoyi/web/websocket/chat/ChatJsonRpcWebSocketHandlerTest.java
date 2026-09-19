package com.ruoyi.web.websocket.chat;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.system.ai.run.ChatRunEventBroker;
import com.ruoyi.system.ai.run.ChatRunService;
import com.ruoyi.system.domain.AiChatRun;
import com.ruoyi.system.service.IAiChatSessionService;
import java.util.Date;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatJsonRpcWebSocketHandlerTest
{
    private ChatSubscriptionRegistry registry;
    private ChatRunService runService;
    private ChatJsonRpcWebSocketHandler handler;
    private WebSocketSession socket;

    @BeforeEach
    void setUp()
    {
        registry = mock(ChatSubscriptionRegistry.class);
        runService = mock(ChatRunService.class);
        handler = new ChatJsonRpcWebSocketHandler(registry, mock(ChatRunEventBroker.class),
                runService, mock(IAiChatSessionService.class));
        socket = mock(WebSocketSession.class);
        when(socket.getId()).thenReturn("socket-1");
        when(socket.getAttributes()).thenReturn(Map.of(
                ChatWebSocketHandshakeInterceptor.USER_ID, 7L,
                ChatWebSocketHandshakeInterceptor.USERNAME, "tester",
                ChatWebSocketHandshakeInterceptor.ADMIN, false));
        when(registry.send(anyString(), anyString())).thenReturn(true);
    }

    @Test
    void runGetUsesTypedProtocolParamsAndKeepsLegacyDateWireFormat()
    {
        AiChatRun run = new AiChatRun();
        run.setRunId("run-1");
        run.setSessionId("session-1");
        run.setStatus("SUCCEEDED");
        run.setCreateTime(new Date(1_700_000_000_000L));
        when(runService.get("run-1", 7L, false)).thenReturn(run);

        handler.handleTextMessage(socket, new TextMessage(
                "{\"jsonrpc\":\"2.0\",\"id\":\"req-1\",\"method\":\"chat.run.get\","
                        + "\"params\":{\"runId\":\"run-1\",\"futureField\":true}}"));

        JSONObject response = sentResponse();
        assertEquals("req-1", response.getString("id"));
        assertEquals("run-1", response.getJSONObject("result").getString("runId"));
        assertTrue(response.getJSONObject("result").get("createTime") instanceof String);
        assertFalse(response.getJSONObject("result").containsKey("userId"));
    }

    @Test
    void positionalParamsAreRejectedWithOriginalRequestId()
    {
        handler.handleTextMessage(socket, new TextMessage(
                "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"chat.ping\",\"params\":[]}"));

        JSONObject response = sentResponse();
        assertEquals(9, response.getInteger("id"));
        assertEquals(-32602, response.getJSONObject("error").getInteger("code"));
    }

    @Test
    void missingTypedFieldIsInvalidParams()
    {
        handler.handleTextMessage(socket, new TextMessage(
                "{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"chat.run.get\",\"params\":{}}"));

        JSONObject response = sentResponse();
        assertEquals(-32602, response.getJSONObject("error").getInteger("code"));
    }

    @Test
    void serverNotificationCannotBeCalledAsClientMethod()
    {
        handler.handleTextMessage(socket, new TextMessage(
                "{\"jsonrpc\":\"2.0\",\"id\":11,\"method\":\"chat.event\",\"params\":{}}"));

        JSONObject response = sentResponse();
        assertEquals(-32601, response.getJSONObject("error").getInteger("code"));
        assertTrue(response.getJSONObject("error").getString("message").contains("Method"));
    }

    private JSONObject sentResponse()
    {
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(registry).send(org.mockito.ArgumentMatchers.eq("socket-1"), json.capture());
        return JSON.parseObject(json.getValue());
    }
}
