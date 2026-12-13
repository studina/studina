package com.studina.dinaapi.ai.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.genai.Client;
import com.google.genai.types.HttpOptions;
import com.studina.dinaapi.ai.settings.UserLlmRuntimeSettings;
import com.studina.dinaapi.ai.settings.UserLlmSettingsService;
import com.studina.dinaapi.auth.DirectusAuthorizationService;
import com.studina.dinaapi.learning.Topic;
import com.studina.dinaapi.learning.TopicCatalogService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.google.genai.GoogleGenAiChatModel;

/** SDKs reales contra HTTP local; no usa modelos, credenciales ni bases reales. */
@Timeout(20)
class TopicClassificationProviderContractTests {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ID = "11111111-1111-1111-1111-111111111111";
    private static final Topic TOPIC = new Topic(ID, "subject", "Algoritmos", "Pasos ordenados.");
    private static final String EXISTING = "{\"existing_topic_ids\":[\"" + ID + "\"],\"new_topics\":[]}";
    private static final String NEW = "{\"new_topics\":[{\"name\":\"Variables\",\"description\":\"Almacenar datos.\"}]}";

    @ParameterizedTest
    @ValueSource(strings = {"google-genai", "openai", "ollama"})
    void sendsOnlyCatalogIdsInTheNativeSchema(String provider) throws Exception {
        try (var fixture = new Fixture(provider, List.of(TOPIC), EXISTING)) {
            assertThat(fixture.invoke()).containsExactly(TOPIC);
            assertThat(fixture.created).isEmpty();
            assertThat(fixture.associated).containsExactly(ID);
            JsonNode schema = fixture.schema();
            assertThat(schema.at("/properties/existing_topic_ids/items/enum"))
                    .isEqualTo(JSON.valueToTree(List.of(ID)));
            assertThat(schema.at("/properties/existing_topic_ids/maxItems").asInt()).isEqualTo(1);
            assertThat(schema.at("/properties/new_topics/maxItems").asInt()).isEqualTo(3);
            assertThat(fixture.requests).hasSize(1);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"google-genai", "openai", "ollama"})
    void anEmptyCatalogCanOnlyCreateNewTopics(String provider) throws Exception {
        try (var fixture = new Fixture(provider, List.of(), NEW)) {
            assertThat(fixture.invoke()).extracting(Topic::name).containsExactly("Variables");
            assertThat(fixture.associated).containsExactly("new-topic");
            var schema = fixture.schema();
            assertThat(schema.path("properties").has("existing_topic_ids")).isFalse();
            assertThat(schema.at("/properties/new_topics/minItems").asInt()).isEqualTo(1);
            assertThat(schema.at("/properties/new_topics/maxItems").asInt()).isEqualTo(3);
            assertThat(schema.path("required")).isEqualTo(JSON.valueToTree(List.of("new_topics")));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"google-genai", "openai", "ollama"})
    void correctsInvalidIdsBeforeAnyWrite(String provider) throws Exception {
        String invalid = "{\"existing_topic_ids\":[\"algoritmo\"],\"new_topics\":[{\"name\":\"No guardar\"}]}";
        try (var fixture = new Fixture(provider, List.of(TOPIC), invalid, EXISTING)) {
            assertThat(fixture.invoke()).containsExactly(TOPIC);
            assertThat(fixture.requests).hasSize(2);
            assertThat(fixture.created).isEmpty();
            assertThat(fixture.associated).containsExactly(ID);
            assertThat(fixture.requests.get(1).toString()).contains("La respuesta anterior no pasó la validación");
        }
    }

    static Stream<Arguments> failedCorrections() {
        String invalidId = "{\"existing_topic_ids\":[\"algoritmo\"]}";
        String invalidName = "{\"new_topics\":[{\"name\":\"Estructuras de control 반복 (Ciclos)\"}]}";
        String invalidDescription = "{\"new_topics\":[{\"name\":\"Ciclos\",\"description\":\"Repetir 반복 instrucciones.\"}]}";
        return Stream.concat(
                Stream.of("google-genai", "openai", "ollama").flatMap(provider -> Stream.of(
                        Arguments.of(provider, invalidId, invalidId),
                        Arguments.of(provider, invalidName, invalidDescription))),
                Stream.of(Arguments.of("google-genai", "{malformed-json", "{malformed-json")));
    }

    @ParameterizedTest
    @MethodSource("failedCorrections")
    void stopsAfterOneUnsuccessfulCorrectionWithoutPartialWrites(
            String provider, String invalid, String correction) throws Exception {
        try (var fixture = new Fixture(provider, List.of(TOPIC), invalid, correction)) {
            assertThatThrownBy(fixture::invoke).isInstanceOf(IllegalArgumentException.class);
            assertThat(fixture.requests).hasSize(2);
            assertThat(fixture.created).isEmpty();
            assertThat(fixture.associated).isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"google-genai", "openai", "ollama"})
    void neverRepeatsClassificationWhenPersistenceFails(String provider) throws Exception {
        try (var fixture = new Fixture(provider, List.of(), NEW)) {
            fixture.failPersistence = true;
            assertThatThrownBy(fixture::invoke).isInstanceOf(IllegalStateException.class)
                    .hasMessage("Storage unavailable");
            assertThat(fixture.requests).hasSize(1);
            assertThat(fixture.associated).isEmpty();
        }
    }

    private static final class Fixture implements AutoCloseable {
        final String provider;
        final List<JsonNode> requests = new ArrayList<>();
        final List<Topic> created = new ArrayList<>();
        final List<String> associated = new ArrayList<>();
        final HttpServer server;
        final java.util.concurrent.ExecutorService executor = Executors.newSingleThreadExecutor();
        final TopicCatalogService service;
        boolean failPersistence;

        Fixture(String provider, List<Topic> catalog, String... outputs) throws Exception {
            this.provider = provider;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            server.createContext("/", exchange -> {
                try {
                    var request = JSON.readTree(exchange.getRequestBody());
                    int index = requests.size();
                    requests.add(request);
                    String content = outputs[Math.min(index, outputs.length - 1)];
                    var response = JSON.createObjectNode();
                    if (provider.equals("google-genai")) {
                        response.put("modelVersion", "gemini-3.5-flash-lite");
                        response.putArray("candidates").addObject().put("finishReason", "STOP")
                                .putObject("content").put("role", "model").putArray("parts")
                                .addObject().put("text", content);
                    } else if (provider.equals("openai")) {
                        response.put("id", "synthetic").put("object", "chat.completion")
                                .put("created", 1).put("model", "gpt-4.1-mini");
                        response.putArray("choices").addObject().put("index", 0).put("finish_reason", "stop")
                                .putObject("message").put("role", "assistant").put("content", content);
                    } else {
                        response.put("model", "llama3.2:3b").put("done", true).put("done_reason", "stop")
                                .putObject("message").put("role", "assistant").put("content", content);
                    }
                    byte[] bytes = JSON.writeValueAsBytes(response);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                } finally {
                    exchange.close();
                }
            });
            server.start();
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            String model = provider.equals("google-genai") ? "gemini-3.5-flash-lite"
                    : provider.equals("openai") ? "gpt-4.1-mini" : "llama3.2:3b";
            var runtime = new UserLlmRuntimeSettings(provider, model, null, model, null, "synthetic-key");
            ChatClient transport;
            if (provider.equals("google-genai")) {
                transport = ChatClient.create(GoogleGenAiChatModel.builder().genAiClient(Client.builder()
                        .apiKey("synthetic-key").httpOptions(HttpOptions.builder().baseUrl(base).build()).build()).build());
            } else {
                transport = new LlmProviderClientFactory(base, base + "/v1", 1).create(runtime, model, 0);
            }
            var settings = mock(UserLlmSettingsService.class);
            when(settings.runtimeFor("user")).thenReturn(Optional.of(runtime));
            var factory = mock(LlmProviderClientFactory.class);
            when(factory.create(any(), anyString(), anyDouble())).thenReturn(transport);
            var client = new SpringAiLlmClient(mock(ChatClient.class), new LlmProperties(), settings, factory);
            service = new TopicCatalogService(mock(DirectusAuthorizationService.class), client) {
                @Override public List<Topic> listForSubject(String subjectId) { return catalog; }
                @Override public Topic createOrReuse(String subjectId, String name, String description) {
                    if (failPersistence) throw new IllegalStateException("Storage unavailable");
                    var topic = new Topic("new-topic", subjectId, name, description);
                    created.add(topic);
                    return topic;
                }
                @Override public void associateFile(String fileId, Topic topic) { associated.add(topic.id()); }
            };
        }

        List<Topic> invoke() {
            return service.detectAndAssociate("subject", "file", "Variables y algoritmos.", "user");
        }

        JsonNode schema() {
            JsonNode request = requests.getFirst();
            if (provider.equals("google-genai")) {
                assertThat(request.at("/generationConfig/responseMimeType").asText()).isEqualTo("application/json");
                assertThat(request.at("/generationConfig/responseSchema").isMissingNode()).isTrue();
                return request.at("/generationConfig/responseJsonSchema");
            }
            if (provider.equals("openai")) {
                assertThat(request.at("/response_format/type").asText()).isEqualTo("json_schema");
                assertThat(request.at("/response_format/json_schema/strict").asBoolean()).isTrue();
                return request.at("/response_format/json_schema/schema");
            }
            assertThat(request.path("format").isObject()).isTrue();
            return request.path("format");
        }

        @Override public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
