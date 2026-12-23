/*
 * Copyright(c) 2015-2025 mirelplatform.
 */
package jp.vemi.mirel.apps.mira.infrastructure.ai;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClient.ChatClientRequestSpec;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.stereotype.Component;

import jp.vemi.mirel.apps.mira.infrastructure.config.MiraAiProperties;
import lombok.extern.slf4j.Slf4j;

/**
 * GitHub Models API クライアント.
 * 
 * <p>
 * Spring AI ChatClient を使用して実装（OpenAI SDKを使用）。
 * </p>
 */
@Slf4j
@Component
public class GitHubModelsClient implements AiProviderClient {

    private static final String PROVIDER_NAME = "github-models";
    private final MiraAiProperties properties;
    private final ChatClient chatClient;
    private final boolean available;

    public GitHubModelsClient(MiraAiProperties properties) {
        this.properties = properties;
        var config = properties.getGithubModels();

        if (config.getApiKey() == null || config.getApiKey().isBlank()) {
            log.warn("GitHub Models API key is not configured. Client will be disabled.");
            this.chatClient = null;
            this.available = false;
        } else {
            this.chatClient = buildChatClient(config);
            this.available = true;
        }
    }

    private ChatClient buildChatClient(MiraAiProperties.GitHubModelsConfig config) {
        log.info("Initializing GitHubModelsClient with model: {}", config.getModel());

        int timeoutSeconds = config.getTimeoutSeconds() != null ? config.getTimeoutSeconds() : 300;
        OpenAiChatOptions.Builder defaults = OpenAiChatOptions.builder()
                .baseUrl(config.getBaseUrl())
                .apiKey(config.getApiKey())
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .model(config.getModel())
                .temperature(config.getTemperature());
        if (isReasoningModel(config.getModel())) {
            defaults.maxCompletionTokens(config.getMaxTokens());
        } else {
            defaults.maxTokens(config.getMaxTokens());
        }
        OpenAiChatOptions options = defaults.build();

        OpenAiChatModel chatModel = OpenAiChatModel.builder()
                .options(options)
                .httpClientBuilderCustomizer(builder -> builder.interceptor(new GitHubModelsInterceptor()))
                .build();

        // 3. Create ChatClient
        return ChatClient.builder(chatModel)
                .build();
    }

    private static boolean isReasoningModel(String model) {
        return model != null && (model.contains("gpt-5") || model.contains("o1") || model.contains("o3"));
    }

    @Override
    public AiResponse chat(AiRequest request) {
        if (!available || chatClient == null) {
            return AiResponse.error("PROVIDER_NOT_AVAILABLE", "GitHub Models is not configured.");
        }

        var config = properties.getGithubModels();
        long startTime = System.currentTimeMillis();

        try {
            // 5. Build Prompt
            List<Message> messages = request.getMessages().stream()
                    .map(this::mapMessage)
                    .collect(Collectors.toList());

            Prompt prompt = new Prompt(messages);
            ChatClientRequestSpec requestSpec = chatClient.prompt(prompt);

            // Add tools to request spec (so they appear in API request)
            if (request.getToolCallbacks() != null) {
                for (org.springframework.ai.tool.ToolCallback tc : request.getToolCallbacks()) {
                    requestSpec.tools(tc);
                }
            }

            // GPT-5/o1 models logic (maxCompletionTokens) is handled in properties/options
            // mostly,
            // but if per-request override is needed, we might need to recreate options.
            // For now assuming default options are sufficient or standard params work.
            // NOTE: Dynamic max_tokens vs max_completion_tokens switch is tricky with
            // pre-built client
            // unless we pass OpenAiChatOptions to call().

            // Check if we need to set maxCompletionTokens dynamically
            boolean isGpt5Model = isReasoningModel(config.getModel());

            Integer tokenLimit = request.getMaxTokens() != null ? request.getMaxTokens() : config.getMaxTokens();

            OpenAiChatOptions.Builder optionsBuilder = OpenAiChatOptions.builder();
            if (isGpt5Model) {
                optionsBuilder.maxCompletionTokens(tokenLimit);
            } else {
                optionsBuilder.maxTokens(tokenLimit);
            }
            if (request.getTemperature() != null) {
                optionsBuilder.temperature(request.getTemperature());
            }
            requestSpec.options(optionsBuilder);

            // Execute
            ChatResponse response = requestSpec
                    .call()
                    .chatResponse();

            long latency = System.currentTimeMillis() - startTime;

            // 7. Map to AiResponse
            if (response.getResult() == null) {
                return AiResponse.error("EMPTY_RESPONSE", "No result");
            }

            String content = response.getResult().getOutput().getText();
            AssistantMessage outputMsg = response.getResult().getOutput();

            List<AiRequest.Message.ToolCall> toolCalls = null;
            if (outputMsg.getToolCalls() != null && !outputMsg.getToolCalls().isEmpty()) {
                toolCalls = outputMsg.getToolCalls().stream()
                        .map(tc -> new AiRequest.Message.ToolCall(tc.id(), tc.type(), tc.name(), tc.arguments()))
                        .collect(Collectors.toList());
            }

            AiResponse.Metadata metadata = AiResponse.Metadata.builder()
                    .model(config.getModel())
                    .latencyMs(latency)
                    .build();

            AiResponse aiResponse = AiResponse.success(content, metadata);
            aiResponse.setToolCalls(toolCalls);
            return aiResponse;

        } catch (com.openai.errors.OpenAIServiceException e) {
            String responseBody = e.body().toString();
            log.error("[GitHubModels] API Request failed: Status={} Body={}", e.statusCode(), responseBody, e);
            return AiResponse.error("API_ERROR", "AIプロバイダーエラー (" + e.statusCode() + "): " + responseBody);
        } catch (Exception e) {
            log.error("[GitHubModels] Request failed: {} (Cause: {})", e.getMessage(), e.getClass().getName(), e);
            return AiResponse.error("REQUEST_FAILED",
                    "システムエラーが発生しました: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    @Override
    public reactor.core.publisher.Flux<AiResponse> stream(AiRequest request) {
        if (!available || chatClient == null) {
            return reactor.core.publisher.Flux
                    .just(AiResponse.error("PROVIDER_NOT_AVAILABLE", "GitHub Models is not configured."));
        }
        var config = properties.getGithubModels();

        try {
            // 5. Build Prompt
            List<Message> messages = request.getMessages().stream()
                    .map(this::mapMessage)
                    .collect(Collectors.toList());

            Prompt prompt = new Prompt(messages);
            ChatClientRequestSpec requestSpec = chatClient.prompt(prompt);

            // Add tools to request spec
            if (request.getToolCallbacks() != null) {
                for (org.springframework.ai.tool.ToolCallback tc : request.getToolCallbacks()) {
                    requestSpec.tools(tc);
                }
            }

            // Dynamic Options
            boolean isGpt5Model = isReasoningModel(config.getModel());

            Integer tokenLimit = request.getMaxTokens() != null ? request.getMaxTokens() : config.getMaxTokens();

            OpenAiChatOptions.Builder optionsBuilder = OpenAiChatOptions.builder();
            if (isGpt5Model) {
                optionsBuilder.maxCompletionTokens(tokenLimit);
            } else {
                optionsBuilder.maxTokens(tokenLimit);
            }
            if (request.getTemperature() != null) {
                optionsBuilder.temperature(request.getTemperature());
            }
            requestSpec.options(optionsBuilder);

            // Execute Stream
            return requestSpec.stream()
                    .chatResponse()
                    .timeout(Duration.ofMinutes(5)) // Fluxレベルでもタイムアウト
                    .map(this::mapStreamResponse)
                    .onErrorResume(e -> {
                        if (e instanceof com.openai.errors.OpenAIServiceException) {
                            com.openai.errors.OpenAIServiceException webEx = (com.openai.errors.OpenAIServiceException) e;
                            String errorBody = webEx.body().toString();
                            log.error("[GitHubModels] Stream API Error: {} Body: {}", webEx.statusCode(), errorBody);

                            String userMessage = "申し訳ございません。AIサービスで一時的なエラーが発生しました。しばらく待ってから再度お試しください。";

                            if (errorBody.contains("extra_body")) {
                                userMessage = "AIモデルの設定に問題があります。システム管理者に連絡してください。";
                                log.error("[GitHubModels] extra_body parameter not supported.");
                            } else if (errorBody.contains("max_completion_tokens")
                                    || errorBody.contains("max_tokens")) {
                                userMessage = "AIモデルのトークン設定に問題があります。システム管理者に連絡してください。";
                            }

                            return reactor.core.publisher.Flux.just(
                                    AiResponse.builder()
                                            .content(userMessage)
                                            .metadata(AiResponse.Metadata.builder().model(config.getModel()).build())
                                            .build());
                        }
                        log.error("[GitHubModels] Stream Request failed", e);
                        return reactor.core.publisher.Flux.just(
                                AiResponse.builder()
                                        .content("申し訳ございません。予期しないエラーが発生しました。")
                                        .metadata(AiResponse.Metadata.builder().model(config.getModel()).build())
                                        .build());
                    });

        } catch (Exception e) {
            log.error("[GitHubModels] Request setup failed", e);
            return reactor.core.publisher.Flux.just(
                    AiResponse.error("SETUP_FAILED", "リクエスト設定中にエラーが発生しました: " + e.getMessage()));
        }
    }

    private AiResponse mapStreamResponse(ChatResponse response) {
        String content = "";
        if (response.getResult() != null && response.getResult().getOutput().getText() != null) {
            content = response.getResult().getOutput().getText();
        }

        List<AiRequest.Message.ToolCall> toolCalls = null;
        if (response.getResult() != null && response.getResult().getOutput().getToolCalls() != null
                && !response.getResult().getOutput().getToolCalls().isEmpty()) {
            toolCalls = response.getResult().getOutput().getToolCalls().stream()
                    .map(tc -> new AiRequest.Message.ToolCall(tc.id(), tc.type(), tc.name(), tc.arguments()))
                    .collect(Collectors.toList());
        }

        AiResponse.Metadata metadata = AiResponse.Metadata.builder()
                .model(properties.getGithubModels().getModel())
                .build();

        AiResponse aiResponse = AiResponse.builder()
                .content(content)
                .metadata(metadata)
                .build();
        aiResponse.setToolCalls(toolCalls);
        return aiResponse;
    }

    private Message mapMessage(AiRequest.Message msg) {
        switch (msg.getRole()) {
            case "user":
                return new UserMessage(msg.getContent());
            case "system":
                return new SystemMessage(msg.getContent());
            case "assistant":
                if (msg.getToolCalls() != null && !msg.getToolCalls().isEmpty()) {
                    List<ToolCall> springToolCalls = msg.getToolCalls().stream()
                            .map(tc -> new ToolCall(tc.getId(), tc.getType(), tc.getName(), tc.getArguments()))
                            .collect(Collectors.toList());
                    return AssistantMessage.builder()
                            .content(msg.getContent())
                            .toolCalls(springToolCalls)
                            .build();
                }
                return AssistantMessage.builder().content(msg.getContent()).build();
            case "tool":
                return ToolResponseMessage.builder()
                        .responses(List.of(
                                new ToolResponseMessage.ToolResponse(
                                        msg.getToolCallId() != null ? msg.getToolCallId() : "unknown_id",
                                        msg.getToolName() != null ? msg.getToolName() : "unknown_name",
                                        msg.getContent())))
                        .build();
            default:
                return new UserMessage(msg.getContent());
        }
    }

    @Override
    public boolean isAvailable() {
        return available;
    }

    @Override
    public String getProviderName() {
        return PROVIDER_NAME;
    }

    @Slf4j
    static class GitHubModelsInterceptor implements okhttp3.Interceptor {
        private final com.fasterxml.jackson.databind.ObjectMapper objectMapper = new com.fasterxml.jackson.databind.ObjectMapper();

        @Override
        public okhttp3.Response intercept(okhttp3.Interceptor.Chain chain) throws java.io.IOException {
            okhttp3.Request request = chain.request();
            okhttp3.RequestBody body = request.body();
            if (body == null || body.isDuplex() || body.isOneShot()) {
                return chain.proceed(request);
            }
            try {
                okio.Buffer buffer = new okio.Buffer();
                body.writeTo(buffer);
                byte[] bytes = buffer.readByteArray();
                if (bytes.length > 0 && objectMapper.readTree(bytes) instanceof com.fasterxml.jackson.databind.node.ObjectNode root) {
                    boolean modified = root.remove("extra_body") != null;
                    if (root.path("messages").isArray()) {
                        for (var message : root.path("messages")) {
                            if (message instanceof com.fasterxml.jackson.databind.node.ObjectNode object
                                    && "assistant".equals(object.path("role").asText())
                                    && object.path("tool_calls").isArray() && !object.path("tool_calls").isEmpty()
                                    && !object.has("content")) {
                                object.putNull("content");
                                modified = true;
                            }
                        }
                    }
                    if (modified) {
                        byte[] updated = objectMapper.writeValueAsBytes(root);
                        request = request.newBuilder().removeHeader("Content-Length")
                                .method(request.method(), okhttp3.RequestBody.create(updated, body.contentType()))
                                .build();
                    }
                }
            } catch (Exception e) {
                log.warn("Failed to normalize GitHub Models request body", e);
            }
            return chain.proceed(request);
        }
    }
}
