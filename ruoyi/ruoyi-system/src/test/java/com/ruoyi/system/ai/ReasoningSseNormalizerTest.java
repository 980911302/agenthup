package com.ruoyi.system.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.web.reactive.function.client.WebClient;

import com.ruoyi.system.ai.run.ChatTurnRunner;

/**
 * Cline 把思考放在 {@code delta.reasoning}。Spring AI 1.1.5 只反序列化
 * {@code reasoning_content},对不上时整段思考被丢掉。
 */
class ReasoningSseNormalizerTest
{
    @Test
    void copiesDeltaReasoningIntoReasoningContent()
    {
        String line = "data: {\"id\":\"c1\",\"choices\":[{\"index\":0,"
                + "\"delta\":{\"reasoning\":\"先想一下\"}}]}";

        String normalized = ReasoningSseNormalizer.normalizeLine(line);

        assertTrue(normalized.contains("\"reasoning_content\":\"先想一下\""), normalized);
        assertTrue(normalized.startsWith("data: "), normalized);
    }

    @Test
    void keepsExistingReasoningContent()
    {
        String line = "data: {\"choices\":[{\"delta\":{"
                + "\"reasoning\":\"cline\","
                + "\"reasoning_content\":\"deepseek\"}}]}";

        String normalized = ReasoningSseNormalizer.normalizeLine(line);

        assertTrue(normalized.contains("\"reasoning_content\":\"deepseek\""), normalized);
        assertFalse(normalized.contains("\"reasoning_content\":\"cline\""), normalized);
    }

    @Test
    void ignoresNonTextAndControlLines()
    {
        assertEquals("data: [DONE]", ReasoningSseNormalizer.normalizeLine("data: [DONE]"));
        assertEquals("", ReasoningSseNormalizer.normalizeLine(""));
        String objectReasoning = "data: {\"choices\":[{\"delta\":{\"reasoning\":{\"encrypted\":\"x\"}}}]}";
        assertEquals(objectReasoning, ReasoningSseNormalizer.normalizeLine(objectReasoning));
        assertEquals("not-json", ReasoningSseNormalizer.normalizeLine("not-json"));
    }

    @Test
    void copiesMessageReasoningForNonStreamShape()
    {
        String line = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"reasoning\":\"想过了\",\"content\":\"好\"}}]}";

        String normalized = ReasoningSseNormalizer.normalizeLine(line);

        assertTrue(normalized.contains("\"reasoning_content\":\"想过了\""), normalized);
        assertTrue(normalized.contains("\"content\":\"好\""), normalized);
    }

    @Test
    void rejoinsReasoningSplitAcrossChunks()
    {
        ReasoningSseNormalizer.StreamBuffer buf = new ReasoningSseNormalizer.StreamBuffer();

        assertEquals("", buf.push("data: {\"choices\":[{\"delta\":{\"rea"));
        String tail = buf.push("soning\":\"先想\"}}]}\n");

        assertTrue(tail.contains("\"reasoning_content\":\"先想\""), tail);
        assertEquals("", buf.flush());
    }

    @Test
    void clineReasoning_reachesExtractReasoning() throws Exception
    {
        String sse = """
                data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"m","choices":[{"index":0,"delta":{"role":"assistant","reasoning":"先想"},"finish_reason":null}]}

                data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"m","choices":[{"index":0,"delta":{"reasoning":"一下","content":"好"},"finish_reason":null}]}

                data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"m","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

                data: [DONE]
                """;
        try (MockWebServer server = new MockWebServer())
        {
            server.start();
            server.enqueue(new MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(sse));
            OpenAiApi api = OpenAiApi.builder()
                    .baseUrl(server.url("/").toString().replaceAll("/$", ""))
                    .apiKey("test-key")
                    .webClientBuilder(WebClient.builder().filter(ReasoningSseNormalizer.filter()))
                    .build();
            OpenAiChatModel model = OpenAiChatModel.builder()
                    .openAiApi(api)
                    .defaultOptions(OpenAiChatOptions.builder()
                            .model("m")
                            .internalToolExecutionEnabled(false)
                            .build())
                    .build();

            StringBuilder reasoning = new StringBuilder();
            StringBuilder text = new StringBuilder();
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<Throwable> error = new AtomicReference<>();
            model.stream(new Prompt("hi")).subscribe(
                    resp -> appendChunk(resp, reasoning, text),
                    e -> {
                        error.set(e);
                        done.countDown();
                    },
                    done::countDown);

            assertTrue(done.await(20, TimeUnit.SECONDS), "流未结束");
            if (error.get() != null)
            {
                throw new AssertionError(error.get());
            }
            assertEquals("先想一下", reasoning.toString());
            assertEquals("好", text.toString());
        }
    }

    private static void appendChunk(ChatResponse resp, StringBuilder reasoning, StringBuilder text)
    {
        if (resp == null || resp.getResult() == null || resp.getResult().getOutput() == null)
        {
            return;
        }
        AssistantMessage output = resp.getResult().getOutput();
        String piece = ChatTurnRunner.extractReasoning(output);
        if (piece != null)
        {
            reasoning.append(piece);
        }
        if (output.getText() != null)
        {
            text.append(output.getText());
        }
    }
}
