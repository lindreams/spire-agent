package com.spire.agent.service;

import com.spire.agent.client.LangChainClient;
import com.spire.agent.tool.CardSearchTool;
import com.spire.agent.tool.CardDetailTool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
public class AgentService {

    private static final Logger log = LoggerFactory.getLogger(AgentService.class);
    private final CardDetailTool cardDetailTool;
    private final LangChainClient langChainClient;
    private final CardSearchTool cardSearchTool;

    private static final int MAX_TOOL_ROUNDS = 5;

    public AgentService(
            LangChainClient langChainClient,
            CardSearchTool cardSearchTool, CardDetailTool cardDetailTool) {
        this.cardDetailTool = cardDetailTool;
        this.langChainClient = langChainClient;
        this.cardSearchTool = cardSearchTool;
    }

    public String chat(String message) {

        // 1. 初始化消息上下文
        List<ChatMessage> messages = new ArrayList<>();

        messages.add(SystemMessage.from("""
                你是一个专业、严谨的杀戮尖塔游戏助手。
                涉及具体卡牌属性和效果时，必须调用卡牌查询工具。
                未指定游戏且代际影响答案时先追问。用户明确给出原始 ID 时直接用 get_card，不能仅凭大写猜 ID。
                只有牌名时先 search_cards，按输入牌名的语言查询。优先看 exactName=true 的候选。
                同名时按用户给出的职业或其他线索消歧；仍不唯一则列出候选并追问，不能默认第一项。
                候选信息足够就回答。需要完整详情或升级时用已确认的同代 externalId 调 get_card，按用户希望的语言返回。
                空列表或 found=false 时说明未找到。缺少可靠升级说明时标明未知，不自行推算升级数值。
                相同查询已有结果时请利用已有结果回答，避免再次发起相同查询。
                根据工具返回的真实数据回答，不得编造。
                """));

        messages.add(UserMessage.from(message));

        int toolRounds = 0;
        var repeatGuard = new RepeatGuard();

        // 2. Agent Loop
        while (true) {

            // 构建模型请求
            ChatRequest request = ChatRequest.builder()
                    .messages(messages)
                    .toolSpecifications(List.of(
                            CardSearchTool.specification(), CardDetailTool.specification()
                    ))
                    .build();

            // 调用模型
            ChatResponse response = langChainClient.chat(request);

            AiMessage aiMessage = response.aiMessage();

            // 3. 模型直接回答，结束循环
            if (!aiMessage.hasToolExecutionRequests()) {
                return aiMessage.text();
            }

            // 4. 限制工具调用轮数
            if (toolRounds >= MAX_TOOL_ROUNDS) {
                return "工具调用轮数达到上限，暂时无法完成回答。";
            }

            var action = repeatGuard.beforeRound(aiMessage.toolExecutionRequests());
            if (action == RepeatGuard.Action.STOP) {
                return "连续三轮请求同一项查询，已停止重复调用。请补充或调整查询条件。";
            }

            // 5. 保存模型的工具调用请求
            messages.add(aiMessage);

            // 6. 执行模型请求的工具
            for (ToolExecutionRequest toolRequest :
                    aiMessage.toolExecutionRequests()) {
                log.info("Tool round={} id={} name={} args={}", toolRounds + 1,
                        toolRequest.id(), toolRequest.name(), toolRequest.arguments());
                String result;
                if (action == RepeatGuard.Action.REUSE) {
                    result = repeatGuard.reuse();
                } else {
                    result = executeTool(toolRequest);
                    repeatGuard.remember(result);
                }
                log.debug("Tool id={} result={}", toolRequest.id(), result);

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

            case "get_card" -> cardDetailTool.execute(request.arguments());
            default -> "未知工具：" + request.name();
        };
    }
}
