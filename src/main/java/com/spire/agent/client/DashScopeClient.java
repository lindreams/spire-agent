package com.spire.agent.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

@Component
public class DashScopeClient {

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    private final String apiKey;
    private final String baseUrl;
    private final String model;

    public DashScopeClient(
            ObjectMapper objectMapper,
            @Value("${dashscope.api-key}") String apiKey,
            @Value("${dashscope.base-url}") String baseUrl,
            @Value("${dashscope.model}") String model) {

        this.objectMapper = objectMapper;
        this.apiKey = apiKey;
        this.baseUrl = baseUrl;
        this.model = model;

        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public String chat(String message) throws Exception {

        // 1. 构建请求消息
        Map<String, Object> requestBody = Map.of(
                "model", model,
                "messages", List.of(
                        Map.of(
                                "role", "system",
                                "content", "你是一个专业、严谨的杀戮尖塔游戏助手。"
                        ),
                        Map.of(
                                "role", "user",
                                "content", message
                        )
                ),
                "temperature", 0.2
        );

        // 2. 将 Java 对象转换为 JSON
        String jsonBody = objectMapper.writeValueAsString(requestBody);

        // 3. 创建 HTTP 请求
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/chat/completions"))
                .timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        jsonBody, StandardCharsets.UTF_8))
                .build();

        // 4. 发送请求
        HttpResponse<String> response = httpClient.send(
                request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
        );

        // 5. 检查 HTTP 状态码
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException(
                    "百炼 API 调用失败，HTTP "
                            + response.statusCode()
                            + ": " + response.body()
            );
        }

        // 6. 解析模型返回的 JSON
        JsonNode root = objectMapper.readTree(response.body());

        // 7. 提取模型回答
        JsonNode content = root.path("choices")
                .path(0)
                .path("message")
                .path("content");

        if (content.isMissingNode() || content.isNull()) {
            throw new IllegalStateException("模型没有返回有效回答");
        }

        return content.asText();
    }
}