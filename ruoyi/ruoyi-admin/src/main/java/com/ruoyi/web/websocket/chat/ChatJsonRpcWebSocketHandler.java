package com.ruoyi.web.websocket.chat;

import com.agenthub.protocol.AgentHubProtocol;
import com.agenthub.protocol.chat.AttachmentInput;
import com.agenthub.protocol.chat.ChatRunSnapshot;
import com.agenthub.protocol.chat.ClientDeclareParams;
import com.agenthub.protocol.chat.ClientDeclareResult;
import com.agenthub.protocol.chat.CreateRunParams;
import com.agenthub.protocol.chat.PingResult;
import com.agenthub.protocol.chat.ReadyNotificationParams;
import com.agenthub.protocol.chat.RunIdParams;
import com.agenthub.protocol.chat.RunSubscribeParams;
import com.agenthub.protocol.chat.RunSubscribeResult;
import com.agenthub.protocol.chat.SessionIdParams;
import com.agenthub.protocol.chat.SessionSubscribeResult;
import com.agenthub.protocol.chat.SubscriptionAck;
import com.agenthub.protocol.chat.ToolResultAck;
import com.agenthub.protocol.chat.ToolResultParams;
import com.agenthub.protocol.rpc.ChatRpcMethods;
import com.agenthub.protocol.rpc.JsonRpcCodec;
import com.agenthub.protocol.rpc.JsonRpcErrorCodes;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONException;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.ai.run.ActiveChatRunException;
import com.ruoyi.system.ai.run.ChatRunAttachment;
import com.ruoyi.system.ai.run.ChatRunCreateCommand;
import com.ruoyi.system.ai.run.ChatRunEventBroker;
import com.ruoyi.system.ai.run.ChatRunEventEnvelope;
import com.ruoyi.system.ai.run.ChatRunService;
import com.ruoyi.system.domain.AiChatRun;
import com.ruoyi.system.service.IAiChatSessionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.List;

/** JSON-RPC 2.0 WebSocket 入口。 */
@Component
public class ChatJsonRpcWebSocketHandler extends TextWebSocketHandler
{
    private static final Logger log = LoggerFactory.getLogger(ChatJsonRpcWebSocketHandler.class);
    private static final JsonRpcCodec PROTOCOL_CODEC = new JsonRpcCodec();

    private final ChatSubscriptionRegistry registry;
    private final ChatRunEventBroker eventBroker;
    private final ChatRunService runService;
    private final IAiChatSessionService sessionService;

    public ChatJsonRpcWebSocketHandler(ChatSubscriptionRegistry registry,
                                       ChatRunEventBroker eventBroker,
                                       ChatRunService runService,
                                       IAiChatSessionService sessionService)
    {
        this.registry = registry;
        this.eventBroker = eventBroker;
        this.runService = runService;
        this.sessionService = sessionService;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session)
    {
        registry.connect(session);
        sendNotification(session.getId(), ChatRpcMethods.READY,
                new ReadyNotificationParams(session.getId(), System.currentTimeMillis()));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message)
    {
        JSONObject request;
        try
        {
            request = JSON.parseObject(message.getPayload());
        }
        catch (JSONException | IllegalArgumentException e)
        {
            sendError(session.getId(), null, JsonRpcErrorCodes.PARSE_ERROR, "Parse error", null);
            return;
        }
        Object id = request != null ? request.get("id") : null;
        boolean hasId = request != null && request.containsKey("id");
        if (request == null || !AgentHubProtocol.JSON_RPC_VERSION.equals(request.getString("jsonrpc"))
                || !(request.get("method") instanceof String method) || method.isBlank()
                || (hasId && id != null && !(id instanceof String) && !(id instanceof Number)))
        {
            // 无法构成合法 Notification 时，应按 JSON-RPC 2.0 返回 id=null 的 Invalid Request。
            sendError(session.getId(), hasId ? id : null,
                    JsonRpcErrorCodes.INVALID_REQUEST, "Invalid Request", null);
            return;
        }

        try
        {
            Object paramsValue = request.get("params");
            if (paramsValue != null && !(paramsValue instanceof JSONObject))
            {
                throw new JsonRpcException(JsonRpcErrorCodes.INVALID_PARAMS,
                        "Invalid params: object expected", null);
            }
            Object result = dispatch(session, method, (JSONObject) paramsValue);
            if (hasId)
            {
                sendResult(session.getId(), id, result);
            }
        }
        catch (JsonRpcException e)
        {
            if (hasId) sendError(session.getId(), id, e.code, e.getMessage(), e.data);
        }
        catch (ActiveChatRunException e)
        {
            if (hasId) sendError(session.getId(), id, JsonRpcErrorCodes.ACTIVE_RUN_CONFLICT,
                    e.getMessage(), snapshot(e.getActiveRun()));
        }
        catch (ServiceException e)
        {
            if (hasId) sendError(session.getId(), id, JsonRpcErrorCodes.SERVER_ERROR, e.getMessage(), null);
        }
        catch (Exception e)
        {
            log.error("处理 JSON-RPC 请求失败: method={}", request.getString("method"), e);
            if (hasId) sendError(session.getId(), id,
                    JsonRpcErrorCodes.INTERNAL_ERROR, "Internal error", null);
        }
    }

    private Object dispatch(WebSocketSession socket, String method, JSONObject params)
    {
        Long userId = (Long) socket.getAttributes().get(ChatWebSocketHandshakeInterceptor.USER_ID);
        String username = (String) socket.getAttributes().get(ChatWebSocketHandshakeInterceptor.USERNAME);
        boolean admin = Boolean.TRUE.equals(socket.getAttributes().get(ChatWebSocketHandshakeInterceptor.ADMIN));
        JSONObject safeParams = params != null ? params : new JSONObject();

        return switch (method)
        {
            case ChatRpcMethods.PING -> new PingResult(true, System.currentTimeMillis());
            case ChatRpcMethods.RUN_CREATE -> createRun(decode(safeParams, CreateRunParams.class),
                    userId, username, admin);
            case ChatRpcMethods.RUN_GET -> snapshot(runService.get(
                    decode(safeParams, RunIdParams.class).runId(), userId, admin));
            case ChatRpcMethods.RUN_CANCEL -> snapshot(runService.cancel(
                    decode(safeParams, RunIdParams.class).runId(), userId, admin));
            case ChatRpcMethods.RUN_SUBSCRIBE -> subscribe(socket.getId(),
                    decode(safeParams, RunSubscribeParams.class), userId, admin);
            case ChatRpcMethods.RUN_UNSUBSCRIBE -> unsubscribe(socket.getId(),
                    decode(safeParams, RunIdParams.class));
            case ChatRpcMethods.SESSION_SUBSCRIBE -> subscribeSession(socket.getId(),
                    decode(safeParams, SessionIdParams.class), userId, admin);
            case ChatRpcMethods.SESSION_UNSUBSCRIBE -> unsubscribeSession(socket.getId(),
                    decode(safeParams, SessionIdParams.class));
            case ChatRpcMethods.SESSION_CLIENT_DECLARE -> declareClient(
                    decode(safeParams, ClientDeclareParams.class), userId, admin);
            case ChatRpcMethods.TOOL_RESULT -> completeChannelTool(
                    decode(safeParams, ToolResultParams.class), userId, admin);
            default -> throw new JsonRpcException(JsonRpcErrorCodes.METHOD_NOT_FOUND,
                    "Method not found", method);
        };
    }

    private ChatRunSnapshot createRun(CreateRunParams params, Long userId, String username, boolean admin)
    {
        List<ChatRunAttachment> attachments = params.attachments().stream()
                .map(ChatJsonRpcWebSocketHandler::attachment).toList();
        return snapshot(runService.create(new ChatRunCreateCommand(
                params.sessionId(), params.agentId(), params.message(), attachments,
                params.clientRequestId(), userId, username, admin, params.kbIds(), params.modelId(),
                params.skillIds(), params.projectId(), params.clientType(), params.capabilitiesVersion(),
                params.clientTools() == null ? null : PROTOCOL_CODEC.write(params.clientTools()))));
    }

    private RunSubscribeResult subscribe(String socketId, RunSubscribeParams params, Long userId, boolean admin)
    {
        String runId = params.runId();
        long afterSeq = params.afterSeq();
        AiChatRun run = runService.get(runId, userId, admin);

        ChatSubscriptionRegistry.Subscription subscription = registry.subscribe(socketId, runId, afterSeq);
        List<ChatRunEventEnvelope> replay = eventBroker.replay(runId, afterSeq);
        registry.replay(subscription, replay);
        // 补发挂起中的渠道工具请求。必须在 replay 之后:补发是一条新 seq 的实时事件,
        // 回放未结束时它只会被压进 pending 队列;更要紧的是 afterSeq 取自 snapshot_seq,
        // 原请求就落在游标之前,replay 本身根本捞不回来。
        int redelivered = runService.redeliverChannelTools(runId);

        // 再读一次状态，覆盖“第一次查询与注册订阅之间刚好结束”的竞态。
        // 即使 Redis Stream 暂时不可用，客户端也能用该快照退出执行中状态。
        return new RunSubscribeResult(snapshot(runService.get(runId, userId, admin)),
                replay.size(), redelivered, subscription.lastSentSeq());
    }

    private SubscriptionAck unsubscribe(String socketId, RunIdParams params)
    {
        String runId = params.runId();
        registry.unsubscribe(socketId, runId);
        return new SubscriptionAck(runId, null, false);
    }

    /**
     * 订阅整个会话的运行生命周期，用于同一会话在多个标签页/浏览器之间实时同步。
     *
     * <p>返回当前活动运行，订阅方可以立刻挂上正在执行的那一轮；之后新一轮开始时
     * 会收到 {@code chat.session.event} 通知，再按 runId 订阅完整事件流。</p>
     */
    private SessionSubscribeResult subscribeSession(String socketId, SessionIdParams params,
                                                     Long userId, boolean admin)
    {
        String sessionId = params.sessionId();
        // 准入校验必须先于注册，否则无权访问的会话也会被挂上监听。
        AiChatRun active = runService.watchableActiveRun(sessionId, userId, admin);
        registry.watchSession(socketId, sessionId);

        return new SessionSubscribeResult(sessionId, snapshot(active));
    }

    private SubscriptionAck unsubscribeSession(String socketId, SessionIdParams params)
    {
        String sessionId = params.sessionId();
        registry.unwatchSession(socketId, sessionId);
        return new SubscriptionAck(null, sessionId, false);
    }

    private ClientDeclareResult declareClient(ClientDeclareParams params, Long userId, boolean admin)
    {
        String toolsJson = params.tools() == null ? "[]" : PROTOCOL_CODEC.write(params.tools());
        var result = sessionService.declareClient(params.sessionId(), params.clientType(),
                params.capabilitiesVersion(), toolsJson, userId, admin);
        return new ClientDeclareResult(true, result.applied(), result.clientType(), result.skipped());
    }

    private ToolResultAck completeChannelTool(ToolResultParams params, Long userId, boolean admin)
    {
        boolean matched = runService.completeChannelTool(
                params.runId(), params.callId(), params.ok(), params.result(), params.error(),
                params.mediaFileId(), params.workspacePath(), userId, admin);
        return new ToolResultAck(true, matched);
    }

    private static <T> T decode(JSONObject params, Class<T> type)
    {
        try
        {
            return PROTOCOL_CODEC.treeToValue(PROTOCOL_CODEC.readTree(params.toJSONString()), type);
        }
        catch (JsonRpcCodec.ProtocolException | IllegalArgumentException e)
        {
            throw new JsonRpcException(JsonRpcErrorCodes.INVALID_PARAMS, "Invalid params", null);
        }
    }

    private static ChatRunAttachment attachment(AttachmentInput input)
    {
        ChatRunAttachment attachment = new ChatRunAttachment();
        attachment.setName(input.name());
        attachment.setPath(input.path());
        attachment.setMime(input.mime());
        attachment.setSize(input.size());
        return attachment;
    }

    private static ChatRunSnapshot snapshot(AiChatRun run)
    {
        if (run == null) return null;
        return new ChatRunSnapshot(run.getRunId(), run.getSessionId(), run.getAgentId(), run.getStatus(),
                run.getInputText(), run.getAttachments(), run.getSnapshotSeq(), run.getErrorCode(),
                run.getErrorMessage(), run.getStartedTime(), run.getFinishedTime(), run.getCreateTime(),
                run.getSkippedSkillIds());
    }

    private void sendResult(String socketId, Object id, Object result)
    {
        JSONObject response = new JSONObject();
        response.put("jsonrpc", AgentHubProtocol.JSON_RPC_VERSION);
        response.put("id", id);
        response.put("result", result);
        registry.send(socketId, response.toJSONString());
    }

    private void sendError(String socketId, Object id, int code, String message, Object data)
    {
        JSONObject error = new JSONObject();
        error.put("code", code);
        error.put("message", message);
        if (data != null) error.put("data", data);
        JSONObject response = new JSONObject();
        response.put("jsonrpc", AgentHubProtocol.JSON_RPC_VERSION);
        response.put("id", id);
        response.put("error", error);
        registry.send(socketId, response.toJSONString());
    }

    private void sendNotification(String socketId, String method, Object params)
    {
        JSONObject notification = new JSONObject();
        notification.put("jsonrpc", AgentHubProtocol.JSON_RPC_VERSION);
        notification.put("method", method);
        notification.put("params", params);
        registry.send(socketId, notification.toJSONString());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status)
    {
        registry.disconnect(session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) throws Exception
    {
        log.debug("WebSocket 传输错误: connectionId={}", session.getId(), exception);
        registry.disconnect(session.getId());
        if (session.isOpen())
        {
            try
            {
                session.close(CloseStatus.SERVER_ERROR);
            }
            catch (IOException ignored) { }
        }
    }

    private static final class JsonRpcException extends RuntimeException
    {
        private final int code;
        private final Object data;

        private JsonRpcException(int code, String message, Object data)
        {
            super(message);
            this.code = code;
            this.data = data;
        }
    }
}
