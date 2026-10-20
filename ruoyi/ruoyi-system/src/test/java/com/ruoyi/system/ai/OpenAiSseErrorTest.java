package com.ruoyi.system.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import com.ruoyi.system.ai.metering.CacheUsageProbe;

/** 使用真实 Spring AI 解析链验证 HTTP 200 中的 SSE 错误不会变成枚举异常或成功。 */
class OpenAiSseErrorTest
{
    @ParameterizedTest
    @ValueSource(strings = {
            "{\"error\":{\"code\":502,\"message\":\"Provider disconnected\"},"
                    + "\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"error\"}]}",
            "{\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"error\","
                    + "\"error\":{\"code\":502,\"message\":\"Provider disconnected\"}}]}",
            "{\"error\":{\"code\":502,\"message\":\"Provider disconnected\"}}"
    })
    void streamErrorExposesUpstreamMessageInsteadOfEnumFailure(String payload) throws Exception
    {
        try (MockWebServer server = new MockWebServer())
        {
            server.start();
            enqueue(server, "data: " + payload + "\n\ndata: [DONE]\n\n");

            RuntimeException transportError = assertThrows(RuntimeException.class,
                    () -> model(server).stream(new Prompt("hi")).blockLast(Duration.ofSeconds(10)));
            // WebClient 会把响应体读取失败包成 WebClientResponseException,Run 取最内层消息。
            Throwable cause = transportError;
            while (cause.getCause() != null)
            {
                cause = cause.getCause();
            }
            NonTransientAiException error = assertInstanceOf(NonTransientAiException.class, cause);

            assertTrue(error.getMessage().contains("Provider disconnected"), error.getMessage());
            assertTrue(error.getMessage().contains("502"), error.getMessage());
            assertFalse(error.getMessage().contains("Cannot deserialize"), error.getMessage());
            assertEquals(1, server.getRequestCount(), "流式失败不能重放已经开始的调用");
        }
    }

    @Test
    void errorFinishReasonWithoutDetailsStillFailsClearly()
    {
        NonTransientAiException error = assertThrows(NonTransientAiException.class,
                () -> ReasoningSseNormalizer.normalizeLine(
                        "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"error\"}]}"));

        assertTrue(error.getMessage().contains("finish_reason=error"), error.getMessage());
    }

    @Test
    void stringErrorIsReportedWithoutDumpingResponseMetadata()
    {
        NonTransientAiException error = assertThrows(NonTransientAiException.class,
                () -> ReasoningSseNormalizer.normalizeLine(
                        "data: {\"error\":\"Upstream unavailable\",\"metadata\":{\"raw\":\"private\"}}"));

        assertTrue(error.getMessage().contains("Upstream unavailable"), error.getMessage());
        assertFalse(error.getMessage().contains("private"), error.getMessage());
    }

    @Test
    void splitErrorAndUnterminatedTailAreChecked()
    {
        ReasoningSseNormalizer.StreamBuffer buffer = new ReasoningSseNormalizer.StreamBuffer();
        assertEquals("", buffer.push("data: {\"choices\":[{\"finish_rea"));
        assertThrows(NonTransientAiException.class,
                () -> buffer.push("son\":\"error\"}]}\n"));

        ReasoningSseNormalizer.StreamBuffer tail = new ReasoningSseNormalizer.StreamBuffer();
        assertEquals("", tail.push("data: {\"error\":{\"message\":\"timeout\"}}"));
        assertThrows(NonTransientAiException.class, tail::flush);
    }

    @ParameterizedTest
    @ValueSource(strings = {"stop", "length", "content_filter"})
    void normalCompletionAndNullErrorStillPassThrough(String finishReason) throws Exception
    {
        try (MockWebServer server = new MockWebServer())
        {
            server.start();
            enqueue(server, "data: {\"id\":\"c1\",\"created\":1,\"model\":\"m\",\"error\":null,"
                    + "\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"ok\"},"
                    + "\"finish_reason\":\"" + finishReason + "\"}]}\n\ndata: [DONE]\n\n");

            var response = model(server).stream(new Prompt("hi")).blockLast(Duration.ofSeconds(10));

            assertEquals("ok", response.getResult().getOutput().getText());
            assertEquals(finishReason.toUpperCase(), response.getResult().getMetadata().getFinishReason());
        }
    }

    @Test
    void malformedJsonIsLeftToExistingParser()
    {
        String line = "data: {\"finish_reason\":\"error\"";
        assertEquals(line, ReasoningSseNormalizer.normalizeLine(line));
    }

    @Test
    void httpErrorsKeepTheirOriginalStatus() throws Exception
    {
        try (MockWebServer server = new MockWebServer())
        {
            server.start();
            server.enqueue(new MockResponse().setResponseCode(401)
                    .setHeader("Content-Type", "application/json")
                    .setBody("{\"error\":{\"code\":401,\"message\":\"Unauthorized\"}}"));

            WebClientResponseException error = assertThrows(WebClientResponseException.class,
                    () -> model(server).stream(new Prompt("hi")).blockLast(Duration.ofSeconds(10)));

            assertEquals(401, error.getStatusCode().value());
            assertTrue(error.getResponseBodyAsString().contains("Unauthorized"));
        }
    }

    private static void enqueue(MockWebServer server, String sse)
    {
        server.enqueue(new MockResponse().setHeader("Content-Type", "text/event-stream").setBody(sse));
    }

    private static OpenAiChatModel model(MockWebServer server)
    {
        OpenAiApi api = OpenAiApi.builder()
                .baseUrl(server.url("/").toString().replaceAll("/$", ""))
                .apiKey("test-key")
                .webClientBuilder(new CacheUsageProbe().decorate(WebClient.builder())
                        .filter(ReasoningSseNormalizer.filter()))
                .build();
        return OpenAiChatModel.builder().openAiApi(api)
                .defaultOptions(OpenAiChatOptions.builder().model("m")
                        .internalToolExecutionEnabled(false).build())
                .build();
    }
}
