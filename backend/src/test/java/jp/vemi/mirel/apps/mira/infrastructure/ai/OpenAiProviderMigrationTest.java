package jp.vemi.mirel.apps.mira.infrastructure.ai;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.github.tomakehurst.wiremock.stubbing.Scenario;
import jp.vemi.mirel.apps.mira.domain.dao.entity.MiraConversation;
import jp.vemi.mirel.apps.mira.domain.dto.request.ChatRequest;
import jp.vemi.mirel.apps.mira.domain.model.ModelCapabilityValidation;
import jp.vemi.mirel.apps.mira.domain.service.*;
import jp.vemi.mirel.foundation.web.api.admin.service.AdminSystemSettingsService;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import java.util.List;
import java.util.Date;
import java.time.Duration;

import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.genai.Client;
import com.google.genai.types.HttpOptions;
import org.springframework.ai.google.genai.GoogleGenAiChatModel;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.fasterxml.jackson.databind.ObjectMapper;
import jp.vemi.mirel.apps.mira.infrastructure.config.MiraAiProperties;

class OpenAiProviderMigrationTest {
    private WireMockServer server;
    private static final String RESPONSE = """
            {"id":"test-completion","object":"chat.completion","created":1,"model":"test-model",
             "choices":[{"index":0,"message":{"role":"assistant","content":"hello"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":2,"completion_tokens":1,"total_tokens":3}}
            """;

    @BeforeEach void start() {
        server = new WireMockServer(options().dynamicPort().bindAddress("127.0.0.1"));
        server.start();
        server.stubFor(post(urlMatching(".*chat/completions.*"))
                .willReturn(okJson(RESPONSE)));
    }

    @AfterEach void stop() { server.stop(); }

    private static AiRequest request() {
        return AiRequest.builder().messages(List.of(AiRequest.Message.user("hello")))
                .maxTokens(78).temperature(0.4).build();
    }

    @Test void githubUsesConfiguredEndpointTokenAndReasoningTokenLimit() throws Exception {
        var p = new MiraAiProperties();
        p.getGithubModels().setApiKey("test-github-token");
        p.getGithubModels().setBaseUrl(server.baseUrl() + "/inference");
        p.getGithubModels().setModel("openai/gpt-5-mini");
        p.getGithubModels().setTimeoutSeconds(2);
        var response = new GitHubModelsClient(p).chat(request());
        assertThat(response.getError()).isNull();
        assertThat(response.getContent()).isEqualTo("hello");
        var sent = server.getAllServeEvents().getFirst().getRequest();
        assertThat(sent.getUrl()).startsWith("/inference/chat/completions");
        assertThat(sent.getHeader("Authorization")).isEqualTo("Bearer test-github-token");
        var json = new ObjectMapper().readTree(sent.getBody());
        assertThat(json.path("model").asText()).isEqualTo("openai/gpt-5-mini");
        assertThat(json.path("max_completion_tokens").asInt()).isEqualTo(78);
        assertThat(json.hasNonNull("max_tokens")).isFalse();
        assertThat(json.has("extra_body")).isFalse();
        assertThat(json.path("messages").get(0).path("content").asText()).isEqualTo("hello");
    }

    @Test void githubStreamPreservesToolHistoryAndTextChunks() throws Exception {
        var p = new MiraAiProperties();
        p.getGithubModels().setApiKey("test-github-token");
        p.getGithubModels().setBaseUrl(server.baseUrl() + "/inference");
        p.getGithubModels().setModel("openai/gpt-5-mini");
        p.getGithubModels().setTimeoutSeconds(2);
        var request = request();
        request.setMessages(List.of(AiRequest.Message.user("hello"),
                AiRequest.Message.builder().role("assistant")
                        .toolCalls(List.of(new AiRequest.Message.ToolCall("call_1", "function", "lookup", "{}")))
                        .build(),
                AiRequest.Message.builder().role("tool").toolCallId("call_1")
                        .toolName("lookup").content("result").build()));
        server.stubFor(post(urlMatching(".*chat/completions.*")).atPriority(1)
                .willReturn(aResponse().withHeader("Content-Type", "text/event-stream")
                        .withBody("""
                                data: {"id":"stream1","object":"chat.completion.chunk","created":1,"model":"test-model","choices":[{"index":0,"delta":{"role":"assistant","content":"hel"},"finish_reason":null}]}

                                data: {"id":"stream1","object":"chat.completion.chunk","created":1,"model":"test-model","choices":[{"index":0,"delta":{"content":"lo"},"finish_reason":"stop"}]}

                                data: [DONE]

                                """)));
        var chunks = new GitHubModelsClient(p).stream(request).collectList().block(Duration.ofSeconds(10));
        assertThat(chunks).isNotNull();
        assertThat(chunks).allSatisfy(chunk -> assertThat(chunk.getError()).isNull());
        assertThat(chunks.stream().map(AiResponse::getContent).collect(java.util.stream.Collectors.joining()))
                .isEqualTo("hello");
        var sent = server.getAllServeEvents().getFirst().getRequest();
        var json = new ObjectMapper().readTree(sent.getBody());
        assertThat(json.path("stream").asBoolean()).isTrue();
        assertThat(json.path("max_completion_tokens").asInt()).isEqualTo(78);
        assertThat(json.hasNonNull("max_tokens")).isFalse();
        assertThat(json.has("extra_body")).isFalse();
        var assistant = json.path("messages").get(1);
        assertThat(assistant.has("content")).isTrue();
        assertThat(assistant.path("content").isNull() || assistant.path("content").isTextual()).isTrue();
        assertThat(assistant.path("tool_calls").get(0).path("id").asText()).isEqualTo("call_1");
        assertThat(json.path("messages").get(2).path("tool_call_id").asText()).isEqualTo("call_1");
    }

    @Test void githubClassicModelRoundTripsSplitStreamToolCallThroughMira() throws Exception {
        var p = new MiraAiProperties();
        p.getGithubModels().setApiKey("test-github-token");
        p.getGithubModels().setBaseUrl(server.baseUrl() + "/inference");
        p.getGithubModels().setModel("openai/gpt-4o");
        p.getGithubModels().setTimeoutSeconds(5);
        var client = new GitHubModelsClient(p);
        var mapper = new ObjectMapper();
        var count = new AtomicInteger();
        var args = new AtomicReference<String>();
        ToolCallback lookup = new ToolCallback() {
            @Override public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("lookup").description("Harmless fixture lookup")
                        .inputSchema("{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}},\"required\":[\"query\"]}")
                        .build();
            }
            @Override public String call(String input) {
                count.incrementAndGet();
                args.set(input);
                return "fixture-result";
            }
        };
        server.stubFor(post(urlMatching(".*chat/completions.*")).atPriority(1)
                .inScenario("tool loop").whenScenarioStateIs(Scenario.STARTED).willSetStateTo("replied")
                .willReturn(aResponse().withHeader("Content-Type", "text/event-stream").withBody("""
                        data: {"id":"call-stream","object":"chat.completion.chunk","created":1,"model":"gpt-4o","choices":[{"index":0,"delta":{"role":"assistant","tool_calls":[{"index":0,"id":"call_fixture","type":"function","function":{"name":"lookup","arguments":"{\\"query\\":"}}]},"finish_reason":null}]}

                        data: {"id":"call-stream","object":"chat.completion.chunk","created":1,"model":"gpt-4o","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\\"hello\\"}"}}]},"finish_reason":null}]}

                        data: {"id":"call-stream","object":"chat.completion.chunk","created":1,"model":"gpt-4o","choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}

                        data: [DONE]

                        """)));
        server.stubFor(post(urlMatching(".*chat/completions.*")).atPriority(1)
                .inScenario("tool loop").whenScenarioStateIs("replied")
                .willReturn(aResponse().withHeader("Content-Type", "text/event-stream").withBody("""
                        data: {"id":"text-stream","object":"chat.completion.chunk","created":2,"model":"gpt-4o","choices":[{"index":0,"delta":{"role":"assistant","content":"done"},"finish_reason":"stop"}]}

                        data: [DONE]

                        """)));
        var factory = mock(AiProviderFactory.class);
        when(factory.createClient("tenant")).thenReturn(client);
        var chat = mock(MiraChatService.class);
        var policy = mock(PolicyEnforcer.class);
        var prompt = mock(PromptBuilder.class);
        var context = mock(MiraContextMergeService.class);
        var capabilities = mock(ModelCapabilityValidator.class);
        var models = mock(ModelSelectionService.class);
        var req = ChatRequest.builder().ragEnabled(false)
                .message(ChatRequest.Message.builder().content("hello").build()).build();
        var aiRequest = request();
        aiRequest.setMessages(new ArrayList<>(aiRequest.getMessages()));
        var conversation = MiraConversation.builder().id("conversation").title("Fixture").build();
        when(policy.validateRequest(req)).thenReturn(new PolicyEnforcer.ValidationResult(true, null));
        when(chat.resolveMode(req)).thenReturn(MiraMode.GENERAL_CHAT);
        when(chat.getOrCreateConversation(null, "tenant", "user", MiraMode.GENERAL_CHAT)).thenReturn(conversation);
        when(chat.loadConversationHistory("conversation", null)).thenReturn(List.of());
        when(context.buildFinalContextPrompt("tenant", null, "user", null)).thenReturn("");
        when(prompt.buildChatRequestWithContext(req, MiraMode.GENERAL_CHAT, List.of(), "")).thenReturn(aiRequest);
        when(models.resolveModel("tenant", "user", null, null)).thenReturn("openai/gpt-4o");
        when(capabilities.validateWithModel(req, "openai/gpt-4o")).thenReturn(ModelCapabilityValidation.success());
        when(chat.resolveTools("tenant", "user", false)).thenReturn(List.of(lookup));
        when(chat.executeTool(any(), anyList())).thenCallRealMethod();
        when(policy.filterResponse("done", null)).thenReturn("done");
        var service = new MiraStreamService(factory, chat, prompt, policy, context,
                mock(MiraAuditService.class), mock(MiraRateLimitService.class), mock(TokenQuotaService.class),
                mock(TokenCounter.class), capabilities, mock(AdminSystemSettingsService.class), models,
                mock(MiraKnowledgeBaseService.class), mock(MiraRagContextBuilder.class));

        var events = service.streamChat(req, "tenant", "user").collectList().block(Duration.ofSeconds(20));
        assertThat(events).isNotNull();
        assertThat(events).noneMatch(e -> e.getType() == MiraStreamResponse.EventType.ERROR);
        assertThat(events.stream().filter(e -> e.getType() == MiraStreamResponse.EventType.DELTA)
                .map(MiraStreamResponse::getContent).collect(java.util.stream.Collectors.joining())).isEqualTo("done");
        assertThat(events.getLast().getType()).isEqualTo(MiraStreamResponse.EventType.DONE);
        assertThat(count.get()).isEqualTo(1);
        assertThat(mapper.readTree(args.get()).path("query").asText()).isEqualTo("hello");
        assertThat(server.getAllServeEvents()).hasSize(2);
        for (var event : server.getAllServeEvents()) {
            var json = mapper.readTree(event.getRequest().getBody());
            assertThat(json.path("max_tokens").asInt()).isEqualTo(78);
            assertThat(json.hasNonNull("max_completion_tokens")).isFalse();
        }
        var lastRequest = mapper.readTree(server.getAllServeEvents().getFirst().getRequest().getBody());
        var messages = lastRequest.path("messages");
        assertThat(messages).hasSize(3);
        assertThat(messages.get(1).path("tool_calls")).hasSize(1);
        assertThat(messages.get(1).path("tool_calls").get(0).path("id").asText()).isEqualTo("call_fixture");
        assertThat(messages.get(2).path("tool_call_id").asText()).isEqualTo("call_fixture");
        assertThat(messages.get(2).path("content").asText()).isEqualTo("fixture-result");
        verify(chat).saveAssistantMessage(eq(conversation), any(), eq("done"));
    }

    @Test void azureUsesConfiguredEndpointDeploymentAndApiKey() throws Exception {
        var p = new MiraAiProperties();
        p.getAzureOpenai().setEndpoint(server.baseUrl());
        p.getAzureOpenai().setApiKey("test-azure-key");
        p.getAzureOpenai().setDeploymentName("test-deployment");
        p.getAzureOpenai().setTimeoutSeconds(2);
        var response = new AzureOpenAiClient(p).chat(request());
        assertThat(response.getError()).isNull();
        assertThat(response.getContent()).isEqualTo("hello");
        var sent = server.getAllServeEvents().getFirst().getRequest();
        assertThat(sent.getUrl()).contains("chat/completions");
        assertThat(sent.getHeader("api-key")).isEqualTo("test-azure-key");
        var json = new ObjectMapper().readTree(sent.getBody());
        assertThat(json.path("model").asText()).isEqualTo("test-deployment");
        assertThat(response.getMetadata().getModel()).isEqualTo("test-deployment");
    }

    @Test void vertexUsesConfiguredProjectModelAndGrounding() throws Exception {
        var p = new MiraAiProperties();
        p.getVertexAi().setProjectId("test-project");
        p.getVertexAi().setLocation("us-central1");
        p.getVertexAi().setModel("gemini-2.5-flash");
        var request = request();
        request.setGoogleSearchRetrieval(true);
        server.stubFor(post(urlMatching(".*:generateContent.*"))
                .willReturn(okJson("""
                        {"modelVersion":"gemini-2.5-flash","candidates":[{"content":{"role":"model","parts":[{"text":"hello"}]},
                         "finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":2,"candidatesTokenCount":1,"totalTokenCount":3}}
                        """)));
        try (var sdk = Client.builder().vertexAI(true).project("test-project")
                .location("us-central1")
                .credentials(GoogleCredentials.create(new AccessToken("test-token",
                        new Date(System.currentTimeMillis() + Duration.ofHours(1).toMillis()))))
                .httpOptions(HttpOptions.builder().baseUrl(server.baseUrl()).build()).build()) {
            var model = GoogleGenAiChatModel.builder().genAiClient(sdk)
                    .options(GoogleGenAiChatOptions.builder().model("gemini-2.5-flash").build()).build();
            var response = new VertexAiGeminiClient(p, model).chat(request);
            assertThat(response.getError()).isNull();
            assertThat(response.getContent()).isEqualTo("hello");
            var sent = server.getAllServeEvents().getFirst().getRequest();
            assertThat(sent.getUrl()).contains("projects/test-project/locations/us-central1",
                    "models/gemini-2.5-flash:generateContent");
            assertThat(sent.getHeader("Authorization")).isEqualTo("Bearer test-token");
            var json = new ObjectMapper().readTree(sent.getBody());
            assertThat(json.path("contents").get(0).path("parts").get(0).path("text").asText()).isEqualTo("hello");
            assertThat(json.path("generationConfig").path("temperature").asDouble()).isCloseTo(0.4,
                    org.assertj.core.data.Offset.offset(0.0001));
            assertThat(json.path("tools").get(0).has("googleSearch")).isTrue();
        }
    }

    @Test void dummyVertexProjectDoesNotAttemptRealCredentials() {
        var p = new MiraAiProperties();
        p.getVertexAi().setProjectId("dev-dummy-project");
        assertThat(new VertexAiGeminiClient(p).isAvailable()).isFalse();
    }
}
