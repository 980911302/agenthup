package com.agenthub.protocol.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 多模态内容进入模型上下文前的门控结果。 */
public record MediaGatedData(int accepted, List<RejectedMedia> rejected)
{
    public MediaGatedData
    {
        if (accepted < 0) throw new IllegalArgumentException("accepted 不能为负数");
        rejected = rejected == null ? List.of() : List.copyOf(rejected);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RejectedMedia(String modality, String label, int count, String reason)
    {
        public RejectedMedia
        {
            if (count < 0) throw new IllegalArgumentException("count 不能为负数");
        }
    }
}
