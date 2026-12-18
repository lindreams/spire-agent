package com.spire.agent.retrieval;

import dev.langchain4j.model.openai.OpenAiEmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class EmbeddingClient {

    private final OpenAiEmbeddingModel embeddingModel;

    public EmbeddingClient(
            @Value("${dashscope.api-key}")String apiKey,
            @Value("${dashscope.base-url}")String baseUrl
    ) {
            this.embeddingModel = OpenAiEmbeddingModel.builder()
            .apiKey(apiKey)
            .baseUrl(baseUrl)
            .modelName("text-embedding-v4")
            .build();
    }

    public float[] embed(String text) {
        if(text == null || text.isBlank()) {
            throw new IllegalArgumentException("待向量化的文本不能为空");
        }
        return embeddingModel.embed(text).content().vector();
    }
}