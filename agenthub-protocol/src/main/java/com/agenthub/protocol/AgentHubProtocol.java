package com.agenthub.protocol;

/** AgentHub 对外协议的稳定版本入口。 */
public final class AgentHubProtocol
{
    public static final String VERSION = "1.0";
    public static final String JSON_RPC_VERSION = "2.0";
    /** CloudEvents 风格运行事件信封版本，不能随 AgentHub API 版本联动修改。 */
    public static final String RUN_EVENT_SPEC_VERSION = "1.0";

    private AgentHubProtocol() { }
}
