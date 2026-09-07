package com.agenthub.protocol.chat;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ClientDeclareResult(
        boolean ok,
        boolean applied,
        String clientType,
        List<String> skipped)
{
    public ClientDeclareResult
    {
        skipped = skipped == null ? List.of() : List.copyOf(skipped);
    }
}
