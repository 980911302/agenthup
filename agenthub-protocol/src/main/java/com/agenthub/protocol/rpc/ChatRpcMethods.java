package com.agenthub.protocol.rpc;

import java.util.Set;

/** 聊天 WebSocket JSON-RPC 方法名的唯一登记表。 */
public final class ChatRpcMethods
{
    public static final String PING = "chat.ping";
    public static final String RUN_CREATE = "chat.run.create";
    public static final String RUN_GET = "chat.run.get";
    public static final String RUN_CANCEL = "chat.run.cancel";
    public static final String RUN_SUBSCRIBE = "chat.run.subscribe";
    public static final String RUN_UNSUBSCRIBE = "chat.run.unsubscribe";
    public static final String SESSION_SUBSCRIBE = "chat.session.subscribe";
    public static final String SESSION_UNSUBSCRIBE = "chat.session.unsubscribe";
    public static final String SESSION_CLIENT_DECLARE = "chat.session.client.declare";
    public static final String TOOL_RESULT = "chat.tool.result";

    public static final String READY = "chat.ready";
    public static final String EVENT = "chat.event";
    public static final String SESSION_EVENT = "chat.session.event";

    /** 旧客户端仍可能识别的服务端通知，保留名称但不要求服务端必须发送。 */
    public static final String USERNAME = "chat.username";
    public static final String ADMIN = "chat.admin";

    public static final Set<String> CLIENT_METHODS = Set.of(
            PING, RUN_CREATE, RUN_GET, RUN_CANCEL, RUN_SUBSCRIBE, RUN_UNSUBSCRIBE,
            SESSION_SUBSCRIBE, SESSION_UNSUBSCRIBE, SESSION_CLIENT_DECLARE, TOOL_RESULT);

    public static final Set<String> SERVER_NOTIFICATIONS = Set.of(
            READY, EVENT, SESSION_EVENT, USERNAME, ADMIN);

    private ChatRpcMethods() { }
}
