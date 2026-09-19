package com.agenthub.protocol.chat;

import com.fasterxml.jackson.annotation.JsonInclude;
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SessionSubscribeResult(String sessionId, ChatRunSnapshot activeRun) { }
