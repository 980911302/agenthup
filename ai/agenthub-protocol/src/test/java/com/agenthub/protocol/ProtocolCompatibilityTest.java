package com.agenthub.protocol;

import com.agenthub.protocol.artifact.UiArtifactNames;
import com.agenthub.protocol.artifact.UiArtifactSpec;
import com.agenthub.protocol.chat.CreateRunParams;
import com.agenthub.protocol.event.RunEventEnvelope;
import com.agenthub.protocol.event.RunEventDataTypes;
import com.agenthub.protocol.event.RunEventNotificationParams;
import com.agenthub.protocol.event.RunEventTypes;
import com.agenthub.protocol.event.RunTerminalData;
import com.agenthub.protocol.rpc.ChatRpcMethods;
import com.agenthub.protocol.rpc.JsonRpcCodec;
import com.agenthub.protocol.rpc.JsonRpcErrorCodes;
import com.agenthub.protocol.rpc.JsonRpcNotification;
import com.agenthub.protocol.rpc.JsonRpcRequest;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProtocolCompatibilityTest
{
    private final JsonRpcCodec codec = new JsonRpcCodec();

    @Test
    void methodRegistryMatchesPublishedSchema()
    {
        JsonNode schema = readJsonResourceUnchecked("/schema/chat-jsonrpc-v1.schema.json");
        assertEquals(ChatRpcMethods.CLIENT_METHODS,
                textSet(schema.path("$defs").path("clientMethod").path("enum")));
        assertEquals(ChatRpcMethods.SERVER_NOTIFICATIONS,
                textSet(schema.path("$defs").path("serverMethod").path("enum")));
    }

    @Test
    void createRunGoldenRequestDecodesToTypedParams() throws IOException
    {
        JsonRpcRequest request = codec.readRequest(fixture("run-create-request.json"));
        assertFalse(request.isNotification());
        assertEquals(ChatRpcMethods.RUN_CREATE, request.method());

        CreateRunParams params = codec.treeToValue(request.params(), CreateRunParams.class);
        assertEquals("session-1", params.sessionId());
        assertEquals(1, params.attachments().size());
        assertTrue(params.kbIds().isEmpty());
        assertEquals("desktop", params.clientType());
    }

    @Test
    void eventGoldenNotificationDecodesV1Envelope() throws IOException
    {
        JsonRpcRequest request = codec.readRequest(fixture("run-event-notification.json"));
        assertTrue(request.isNotification());
        assertEquals(ChatRpcMethods.EVENT, request.method());

        RunEventNotificationParams params = codec.treeToValue(
                request.params(), RunEventNotificationParams.class);
        assertEquals(2, params.seq());
        assertEquals(RunEventTypes.TEXT_DELTA, params.eventV1().type());
        assertEquals(com.agenthub.protocol.event.TextDeltaData.class,
                RunEventDataTypes.typeFor(params.eventV1().type()));
        assertEquals("你好", params.eventV1().data().path("text").asText());
    }

    @Test
    void eventTimeUsesPortableIso8601Format()
    {
        JsonNode data = codec.valueToTree(new com.agenthub.protocol.event.TextDeltaData(
                "ok", null, "answer", null));
        RunEventEnvelope event = new RunEventEnvelope("1.0", RunEventTypes.TEXT_DELTA,
                "evt-1", java.time.Instant.parse("2026-08-26T00:00:00Z"),
                "run/r1", 1, data);
        JsonNode json = codec.valueToTree(event);
        assertEquals("2026-08-26T00:00:00Z", json.path("time").asText());
        assertFalse(json.path("data").has("owner"));
    }

    @Test
    void notificationDoesNotAccidentallySerializeAnId()
    {
        JsonNode params = codec.valueToTree(new com.agenthub.protocol.chat.PingResult(
                true, 1787702400000L));
        String json = codec.write(JsonRpcNotification.of(ChatRpcMethods.READY, params));
        JsonNode parsed = codec.valueToTree(codec.readRequest(json));
        assertFalse(parsed.has("id"));
        assertFalse(parsed.has("notification"));
    }

    @Test
    void parserReturnsStableJsonRpcErrors()
    {
        JsonRpcCodec.ProtocolException parse = assertThrows(
                JsonRpcCodec.ProtocolException.class, () -> codec.readRequest("{"));
        assertEquals(JsonRpcErrorCodes.PARSE_ERROR, parse.code());

        JsonRpcCodec.ProtocolException invalidParams = assertThrows(
                JsonRpcCodec.ProtocolException.class,
                () -> codec.readRequest("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"chat.ping\",\"params\":true}"));
        assertEquals(JsonRpcErrorCodes.INVALID_PARAMS, invalidParams.code());

        JsonRpcCodec.ProtocolException positionalParams = assertThrows(
                JsonRpcCodec.ProtocolException.class,
                () -> codec.readRequest("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"chat.ping\",\"params\":[]}"));
        assertEquals(JsonRpcErrorCodes.INVALID_PARAMS, positionalParams.code());
    }

    @Test
    void typedParamsIgnoreFutureOptionalFields()
    {
        JsonNode params = codec.valueToTree(java.util.Map.of(
                "runId", "run-1", "afterSeq", 2, "futureField", true));
        com.agenthub.protocol.chat.RunSubscribeParams decoded = codec.treeToValue(
                params, com.agenthub.protocol.chat.RunSubscribeParams.class);
        assertEquals("run-1", decoded.runId());
        assertEquals(2, decoded.afterSeq());
    }

    @Test
    void uiArtifactCompatibilityRangeIsCentralized()
    {
        UiArtifactSpec references = UiArtifactSpec.find(UiArtifactNames.KB_REFERENCES);
        assertNotNull(references);
        assertTrue(references.supports(2));
        assertFalse(references.supports(1));
        assertFalse(references.supports(3));
    }

    @Test
    void schemasArePackagedWithTheSdk() throws IOException
    {
        assertNotNull(getClass().getResource("/schema/chat-jsonrpc-v1.schema.json"));
        assertNotNull(getClass().getResource("/schema/run-event-v1.schema.json"));
        assertNotNull(getClass().getResource("/META-INF/agenthub/protocol-version.txt"));
        assertEquals("AgentHub Chat JSON-RPC v1",
                readJsonResource("/schema/chat-jsonrpc-v1.schema.json")
                        .path("title").asText());
    }

    @Test
    void goldenFixturesPassRealJsonSchemaValidation() throws IOException
    {
        JsonSchema chatSchema = schema("/schema/chat-jsonrpc-v1.schema.json");
        JsonSchema eventSchema = schema("/schema/run-event-v1.schema.json");
        JsonNode create = codec.readTree(fixture("run-create-request.json"));
        JsonNode notification = codec.readTree(fixture("run-event-notification.json"));

        assertTrue(chatSchema.validate(create).isEmpty(), chatSchema.validate(create).toString());
        assertTrue(chatSchema.validate(notification).isEmpty(), chatSchema.validate(notification).toString());
        assertTrue(eventSchema.validate(notification.path("params").path("eventV1")).isEmpty(),
                eventSchema.validate(notification.path("params").path("eventV1")).toString());
    }

    @Test
    void schemaRejectsPositionalParamsAndServerMethodAsClientRequest()
    {
        JsonSchema schema = schemaUnchecked("/schema/chat-jsonrpc-v1.schema.json");
        JsonNode positional = codec.readTree(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"chat.ping\",\"params\":[]}");
        JsonNode reversedDirection = codec.readTree(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"chat.event\",\"params\":{}}");
        assertFalse(schema.validate(positional).isEmpty());
        assertFalse(schema.validate(reversedDirection).isEmpty());
    }

    @Test
    void schemaAllowsFutureOptionalParamAndEventFields()
    {
        JsonSchema chatSchema = schemaUnchecked("/schema/chat-jsonrpc-v1.schema.json");
        JsonSchema eventSchema = schemaUnchecked("/schema/run-event-v1.schema.json");
        JsonNode request = codec.readTree("""
                {"jsonrpc":"2.0","id":"1","method":"chat.run.get",
                 "params":{"runId":"run-1","futureField":true}}
                """);
        JsonNode event = codec.readTree("""
                {"specversion":"1.0","type":"ai.run.text.delta","id":"evt-1",
                 "time":"2026-09-06T00:00:00Z","subject":"run/run-1","sequence":1,
                 "data":{"text":"ok"},"traceparent":"future"}
                """);
        assertTrue(chatSchema.validate(request).isEmpty(), chatSchema.validate(request).toString());
        assertTrue(eventSchema.validate(event).isEmpty(), eventSchema.validate(event).toString());
    }

    @Test
    void terminalEventsKeepStatusCodeAndMessage()
    {
        for (String type : Set.of(RunEventTypes.FAILED, RunEventTypes.CANCELLED, RunEventTypes.INTERRUPTED))
        {
            assertEquals(RunTerminalData.class, RunEventDataTypes.typeFor(type));
        }
        RunTerminalData data = codec.treeToValue(codec.readTree(
                "{\"status\":\"CANCELLED\",\"code\":\"CANCELLED_BY_USER\",\"message\":\"运行已取消\"}"),
                RunTerminalData.class);
        assertEquals("CANCELLED", data.status());
        assertEquals("CANCELLED_BY_USER", data.code());
        assertEquals("运行已取消", data.message());
    }

    private String fixture(String name) throws IOException
    {
        try (InputStream input = getClass().getResourceAsStream("/fixtures/" + name))
        {
            assertNotNull(input, name);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private JsonNode readJsonResource(String name) throws IOException
    {
        try (InputStream input = getClass().getResourceAsStream(name))
        {
            assertNotNull(input, name);
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(input);
        }
    }

    private JsonSchema schema(String name) throws IOException
    {
        try (InputStream input = getClass().getResourceAsStream(name))
        {
            assertNotNull(input, name);
            return JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(input);
        }
    }

    private JsonSchema schemaUnchecked(String name)
    {
        try
        {
            return schema(name);
        }
        catch (IOException e)
        {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode readJsonResourceUnchecked(String name)
    {
        try
        {
            return readJsonResource(name);
        }
        catch (IOException e)
        {
            throw new IllegalStateException(e);
        }
    }

    private static Set<String> textSet(JsonNode values)
    {
        Set<String> result = new HashSet<>();
        values.forEach(value -> result.add(value.asText()));
        return Set.copyOf(result);
    }
}
