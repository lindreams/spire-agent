package com.spire.agent.client;

import com.spire.agent.tool.CardSearchTool;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.OpenAiChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class LangChainClient {

    private final ChatModel chatModel;

    public LangChainClient(
            @Value("${dashscope.api-key}") String apiKey,
            @Value("${dashscope.base-url}") String baseUrl,
            @Value("${dashscope.model}") String modelName) {

        this.chatModel = OpenAiChatModel.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .modelName(modelName)
                .temperature(0.2)
                .build();
    }

    public ChatResponse chat(ChatRequest request) {
        return chatModel.chat(request);
    }
}