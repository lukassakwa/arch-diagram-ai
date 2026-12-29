package com.archdiagram.llm;

import dev.langchain4j.http.client.HttpClientBuilderLoader;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiResponsesChatModel;

import java.time.Duration;
import java.util.List;

/** Buduje {@link ChatModel} dla OpenAI z {@link LlmConfig}. */
public final class OpenAiModelFactory {

    private static final Duration TIMEOUT = Duration.ofSeconds(90);
    private static final Duration LEAD_TIMEOUT = Duration.ofSeconds(240);

    private OpenAiModelFactory() {
    }

    public static ChatModel create(LlmConfig config) {
        return OpenAiChatModel.builder()
            .apiKey(config.apiKey())
            .modelName(config.modelName())
            .supportedCapabilities(Capability.RESPONSE_FORMAT_JSON_SCHEMA)
            .strictJsonSchema(true)
            .build();
    }

    public static ChatModel createReasoning(LlmConfig config) {
        return createReasoning(config, config.modelName(), "low", TIMEOUT);
    }

    public static ChatModel createLead(LlmConfig config) {
        return createReasoning(config, config.leadModelName(), "medium", LEAD_TIMEOUT);
    }

    private static ChatModel createReasoning(LlmConfig config, String modelName, String effort, Duration timeout) {
        return OpenAiResponsesChatModel.builder()
            .httpClientBuilder(HttpClientBuilderLoader.loadHttpClientBuilder().connectTimeout(timeout).readTimeout(timeout))
            .apiKey(config.apiKey())
            .modelName(modelName)
            .strictJsonSchema(true)
            .reasoningEffort(effort)
            .store(false)
            .include(List.of("reasoning.encrypted_content"))
            .build();
    }
}
