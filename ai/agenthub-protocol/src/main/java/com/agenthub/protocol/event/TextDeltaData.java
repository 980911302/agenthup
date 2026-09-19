package com.agenthub.protocol.event;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record TextDeltaData(String text, String owner, String stepId, String parentStepId) { }
