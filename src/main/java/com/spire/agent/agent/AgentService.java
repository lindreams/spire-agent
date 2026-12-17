package com.spire.agent.service;

import com.spire.agent.client.LangChainClient;
import com.spire.agent.tool.CardSearchTool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
public class AgentService {

    private final LangChainClient langChainClient;
    private final CardSearchTool cardSearchTool;

    private static final int MAX_TOOL_ROUNDS = 5;

    public AgentService(
            LangChainClient langChainClient,
            CardSearchTool cardSearchTool) {
        this.langChainClient = langChainClient;
        this.cardSearchTool = cardSearchTool;
    }

    public String chat(String message) {

        // 1. 初始化消息上下文
        List<ChatMessage> messages = new ArrayList<>();

        messages.add(SystemMessage.from("""
                你是一个专业、严谨的杀戮尖塔游戏助手。
                涉及具体卡牌属性和效果时，必须调用卡牌查询工具。
                根据工具返回的真实数据回答，不得编造。
                """));

        messages.add(UserMessage.from(message));

        int toolRounds = 0;

        // 2. Agent Loop
        while (true) {

            // 构建模型请求
            ChatRequest request = ChatRequest.builder()
                    .messages(messages)
                    .toolSpecifications(List.of(
                            CardSearchTool.specification()
                    ))
                    .build();

            // 调用模型
            ChatResponse response = langChainClient.chat(request);

            AiMessage aiMessage = response.aiMessage();

            System.out.println("模型调用轮次：" + (toolRounds + 1));
            System.out.println("模型响应：" + aiMessage);
            //暂时

            // 3. 模型直接回答，结束循环
            if (!aiMessage.hasToolExecutionRequests()) {
                return aiMessage.text();
            }

            // 4. 限制工具调用轮数
            if (toolRounds >= MAX_TOOL_ROUNDS) {
                return "工具调用轮数达到上限，暂时无法完成回答。";
            }

            // 5. 保存模型的工具调用请求
            messages.add(aiMessage);

            // 6. 执行模型请求的工具
            for (ToolExecutionRequest toolRequest :
                    aiMessage.toolExecutionRequests()) {
                System.out.println("工具名称：" + toolRequest.name());
                System.out.println("工具参数：" + toolRequest.arguments());

                String result = executeTool(toolRequest);

                System.out.println("工具结果：" + result);

                // 7. 将工具结果交还给模型
                ToolExecutionResultMessage resultMessage =
                        ToolExecutionResultMessage.from(
                                toolRequest,
                                result
                        );

                messages.add(resultMessage);
            }

            toolRounds++;
        }
    }

    // 工具分发
    private String executeTool(ToolExecutionRequest request) {

        return switch (request.name()) {
            case "search_cards" ->
                    cardSearchTool.execute(request.arguments());

            default -> "未知工具：" + request.name();
        };
    }
}