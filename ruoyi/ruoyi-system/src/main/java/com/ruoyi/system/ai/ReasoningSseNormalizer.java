package com.ruoyi.system.ai;

import java.nio.charset.StandardCharsets;

import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import reactor.core.publisher.Flux;

/**
 * 把上游思考字段收成 Spring AI 认得的 {@code reasoning_content}。
 *
 * <p>Spring AI 1.1.5 的 {@code ChatCompletionMessage} 只声明了
 * {@code @JsonProperty("reasoning_content")}。Cline 的流式块把同一段文字放在
 * {@code delta.reasoning}(另有 {@code reasoning_details}),Jackson 会把这个未知字段丢掉,
 * 思考开关打开也写不出 THINKING 行。这里在进 Spring AI 之前,把文本型 {@code reasoning}
 * 抄到 {@code reasoning_content}。已有非空 {@code reasoning_content} 时不动,避免盖掉
 * DeepSeek 官方字段。
 *
 * <p>同时在 Spring AI 反序列化前识别上游 SSE 错误。兼容渠道会在 HTTP 200 的流中
 * 发送 {@code error} 或 {@code finish_reason="error"},后者不在 Spring AI 的枚举内。
 * 必须把真实错误转成失败信号,不能改成 stop 或忽略,否则残缺回答/工具调用会被当作成功。
 */
public final class ReasoningSseNormalizer
{
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ReasoningSseNormalizer()
    {
    }

    /**
     * 挂到聊天模型的 WebClient 上。按行改写 SSE,半行留到下一个 chunk。
     * JSON 解析失败时原样透传;上游显式错误则终止流。
     */
    public static ExchangeFilterFunction filter()
    {
        return (request, next) -> next.exchange(request).map(ReasoningSseNormalizer::rewriteBody);
    }

    /**
     * 一个连接一份。TCP 块边界不保证落在换行上,先拼完整行再改写。
     */
    public static final class StreamBuffer
    {
        private final StringBuilder pending = new StringBuilder();

        /** 返回已经可以下发的完整行(含换行);半行留在内部。 */
        public String push(String chunk)
        {
            if (chunk == null || chunk.isEmpty())
            {
                return "";
            }
            pending.append(chunk);
            StringBuilder out = new StringBuilder();
            int nl;
            while ((nl = indexOfNewline(pending)) >= 0)
            {
                String line = pending.substring(0, nl);
                pending.delete(0, nl + 1);
                if (line.endsWith("\r"))
                {
                    line = line.substring(0, line.length() - 1);
                }
                out.append(normalizeLine(line)).append('\n');
            }
            return out.toString();
        }

        /** 流结束时吐出没有换行的尾巴。 */
        public String flush()
        {
            if (pending.length() == 0)
            {
                return "";
            }
            String tail = pending.toString();
            pending.setLength(0);
            if (tail.endsWith("\r"))
            {
                tail = tail.substring(0, tail.length() - 1);
            }
            return normalizeLine(tail);
        }
    }

    private static ClientResponse rewriteBody(ClientResponse response)
    {
        // HTTP 错误保留 WebClient 原生的状态码与异常处理,这里只适配成功响应中的流内错误。
        if (!response.statusCode().is2xxSuccessful())
        {
            return response;
        }
        StreamBuffer buffer = new StreamBuffer();
        DefaultDataBufferFactory factory = new DefaultDataBufferFactory();
        return response.mutate()
                .body(flux -> flux.concatMap(db -> emit(buffer.push(readUtf8(db)), factory))
                        .concatWith(Flux.defer(() -> emit(buffer.flush(), factory))))
                .build();
    }

    private static String readUtf8(DataBuffer buffer)
    {
        try
        {
            return buffer.toString(StandardCharsets.UTF_8);
        }
        finally
        {
            DataBufferUtils.release(buffer);
        }
    }

    private static Flux<DataBuffer> emit(String text, DefaultDataBufferFactory factory)
    {
        if (text == null || text.isEmpty())
        {
            return Flux.empty();
        }
        return Flux.just(factory.wrap(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static int indexOfNewline(StringBuilder sb)
    {
        for (int i = 0; i < sb.length(); i++)
        {
            if (sb.charAt(i) == '\n')
            {
                return i;
            }
        }
        return -1;
    }

    public static String normalizeLine(String line)
    {
        if (line == null || line.isEmpty())
        {
            return line;
        }
        String trimmed = line.trim();
        if (trimmed.isEmpty() || "data: [DONE]".equals(trimmed) || "[DONE]".equals(trimmed))
        {
            return line;
        }
        String prefix = "";
        String json = line;
        if (trimmed.startsWith("data:"))
        {
            int marker = line.indexOf("data:");
            int jsonStart = marker + "data:".length();
            if (jsonStart < line.length() && line.charAt(jsonStart) == ' ')
            {
                jsonStart++;
            }
            prefix = line.substring(0, jsonStart);
            json = line.substring(jsonStart);
        }
        String payload = json.trim();
        if (payload.isEmpty() || "[DONE]".equals(payload)
                || (!payload.contains("\"reasoning\"") && !payload.contains("\"error\"")))
        {
            return line;
        }
        JsonNode root;
        try
        {
            root = MAPPER.readTree(payload);
        }
        catch (JsonProcessingException ignored)
        {
            return line;
        }
        if (!(root instanceof ObjectNode))
        {
            return line;
        }
        // 放在容错解析的 catch 外面:上游失败不能被吞掉再送去做枚举反序列化。
        checkUpstreamError(root);
        if (!copyChoices(root.get("choices")))
        {
            return line;
        }
        return prefix + root;
    }

    private static void checkUpstreamError(JsonNode root)
    {
        JsonNode error = root.get("error");
        if (error != null && !error.isNull())
        {
            throw upstreamError(error);
        }
        JsonNode choices = root.get("choices");
        if (choices == null || !choices.isArray())
        {
            return;
        }
        for (JsonNode choice : choices)
        {
            error = choice.get("error");
            if (error != null && !error.isNull())
            {
                throw upstreamError(error);
            }
            if ("error".equals(choice.path("finish_reason").asText()))
            {
                throw new NonTransientAiException("上游模型流式响应失败（finish_reason=error，未提供错误详情）");
            }
        }
    }

    private static NonTransientAiException upstreamError(JsonNode error)
    {
        // 只输出 message/code,不把 metadata、原始响应或请求内容塞进前端错误。
        String message = error.isTextual() ? error.asText() : scalarText(error.get("message"));
        String code = scalarText(error.get("code"));
        String detail = message == null || message.isBlank() ? "上游未提供错误详情" : message;
        return new NonTransientAiException("上游模型流式响应失败"
                + (code == null || code.isBlank() ? "" : "（code=" + code + "）") + "：" + detail);
    }

    private static String scalarText(JsonNode node)
    {
        return node != null && !node.isNull() && node.isValueNode() ? node.asText() : null;
    }

    private static boolean copyChoices(JsonNode choices)
    {
        if (choices == null || !choices.isArray())
        {
            return false;
        }
        boolean changed = false;
        for (JsonNode choice : choices)
        {
            if (!(choice instanceof ObjectNode choiceObj))
            {
                continue;
            }
            if (copyReasoning(choiceObj.get("delta")) || copyReasoning(choiceObj.get("message")))
            {
                changed = true;
            }
        }
        return changed;
    }

    /** 只抄非空字符串。对象形态(如加密的 reasoning_details)留给原字段。 */
    private static boolean copyReasoning(JsonNode node)
    {
        if (!(node instanceof ObjectNode obj))
        {
            return false;
        }
        JsonNode existing = obj.get("reasoning_content");
        if (existing != null && existing.isTextual() && !existing.asText().isEmpty())
        {
            return false;
        }
        JsonNode reasoning = obj.get("reasoning");
        if (reasoning == null || !reasoning.isTextual() || reasoning.asText().isEmpty())
        {
            return false;
        }
        obj.put("reasoning_content", reasoning.asText());
        return true;
    }
}
