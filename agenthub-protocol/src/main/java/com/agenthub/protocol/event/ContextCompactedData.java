package com.agenthub.protocol.event;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ContextCompactedData(
        int tokensBefore,
        int tokensAfter,
        Integer pairsCleared,
        Integer turnsDropped,
        String kind) { }
