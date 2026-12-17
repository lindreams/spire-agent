package com.spire.agent.client;

import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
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

    public String chat(String message) {
        ChatRequest request = ChatRequest.builder()
                .messages(List.of(
                        SystemMessage.from(
                                "你是一个专业、严谨的杀戮尖塔游戏助手。"
                        ),
                        UserMessage.from(message)
                ))
                .build();
        return chatModel.chat(request).aiMessage().text();
    }
}