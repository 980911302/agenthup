package com.agenthub.protocol.event;

/** @deprecated 请使用包含 status/code/message 的 {@link RunTerminalData}。 */
@Deprecated(forRemoval = false)
public record RunFailedData(String message) { }
