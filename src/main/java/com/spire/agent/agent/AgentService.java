package com.spire.agent.service;

import com.spire.agent.client.LangChainClient;
import com.spire.agent.tool.ToolRegistry;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;

import static com.spire.agent.service.ExecutionBudget.Decision.ALLOW;
import static com.spire.agent.service.ExecutionBudget.Phase.*;

@Service
public class AgentService {

    private static final Logger log = LoggerFactory.getLogger(AgentService.class);
    private final LangChainClient langChainClient;
    private final ToolRegistry toolRegistry;

    private final ExecutionBudget.Limits limits;

    @Autowired
    public AgentService(LangChainClient client, ToolRegistry registry) {
        this(client, registry, ExecutionBudget.Limits.defaults());
    }

    AgentService(LangChainClient client, ToolRegistry registry, ExecutionBudget.Limits limits) {
        this.langChainClient = client;
        this.toolRegistry = registry;
        this.limits = limits;
    }

    public String chat(String message) {

        return chatWithTrace(message).answer;
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    public AgentTrace chatWithTrace(String message) {
        var trace = new AgentTrace(message);
        var budget = new ExecutionBudget(limits);
        long start = System.nanoTime();
        try {
            run(message, trace, budget);
            return trace;
        } catch (RuntimeException e) {
            trace.error = e.getClass().getName();
            throw e;
        } finally {
            trace.budgetUsed = budget.snapshot();
            trace.toolCalls = trace.budgetUsed.callsUsed();
            trace.elapsedMs = AgentTrace.millis(start);
            log.info("agent_trace {}", JSON.writeValueAsString(trace));
        }
    }

    private String run(String message, AgentTrace trace, ExecutionBudget budget) {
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

        var repeatGuard = new RepeatGuard();
        var evidence = new ArrayList<FinalSynthesis.Observation>();
        while (true) {
            var admission = budget.checkModel(ASK);
            if (admission != ALLOW) {
                return finishWithEvidence(trace, budget, evidence, admission.name());
            }
            var request = ChatRequest.builder().messages(messages)
                    .toolSpecifications(toolRegistry.specifications()).build();
            admission = budget.beginModel(ASK);
            if (admission != ALLOW) {
                return finishWithEvidence(trace, budget, evidence, admission.name());
            }
            var response = trace.model(ASK, budget, () -> langChainClient.chat(request));
            var ai = response.aiMessage();
            if (completeAnswer(response)) return trace.finish("ANSWER", ai.text());
            if (response.finishReason() == FinishReason.CONTENT_FILTER) {
                return trace.finish("DEGRADED", "本次请求无法完成。");
            }
            if (response.finishReason() != FinishReason.TOOL_EXECUTION || !validBatch(ai)) {
                String reason = response.finishReason() == FinishReason.LENGTH ? "LENGTH" : "INVALID_RESPONSE";
                trace.rounds.getLast().calls.forEach(call -> call.skipReason = reason);
                return finishWithEvidence(trace, budget, evidence, reason);
            }

            if (budget.beginRound() != ALLOW) throw new IllegalStateException("Unexpected tool round");
            var action = repeatGuard.beforeRound(ai.toolExecutionRequests());
            var round = trace.rounds.getLast();
            int roundNumber = budget.snapshot().roundsUsed();
            var batch = new ArrayList<ChatMessage>();
            batch.add(ai);
            for (int i = 0; i < round.calls.size(); i++) {
                var call = round.calls.get(i);
                var tool = ai.toolExecutionRequests().get(i);
                String result = dispatch(call, repeatGuard, action, budget, roundNumber, i);
                batch.add(ToolExecutionResultMessage.from(tool, result));
                evidence.add(new FinalSynthesis.Observation(roundNumber, call.id, call.name,
                        call.arguments, call.status, result));
            }
            messages.addAll(batch);
            round.batchCommitted = true;
            if (action == RepeatGuard.Action.STOP) {
                return finishWithEvidence(trace, budget, evidence, "REPEAT_STOP");
            }
        }
    }

    private static boolean completeAnswer(ChatResponse response) {
        var ai = response.aiMessage();
        return response.finishReason() == FinishReason.STOP && !ai.hasToolExecutionRequests()
                && ai.text() != null && !ai.text().isBlank();
    }

    private static boolean validBatch(AiMessage ai) {
        var ids = new HashSet<String>();
        for (ToolExecutionRequest tool : ai.toolExecutionRequests()) {
            if (tool.id() == null || tool.id().isBlank() || !ids.add(tool.id())
                    || tool.name() == null || tool.name().isBlank()) return false;
        }
        return !ids.isEmpty();
    }

    private String dispatch(AgentTrace.Call call, RepeatGuard guard, RepeatGuard.Action action,
                            ExecutionBudget budget, int round, int ordinal) {
        if (action == RepeatGuard.Action.REUSE) return call.run(true, guard::reuse);
        if (action == RepeatGuard.Action.STOP) {
            call.skipReason = "REPEAT_STOP";
        } else {
            var decision = budget.tryStartCall(round, ordinal);
            if (decision != ALLOW) call.skipReason = decision.name();
        }
        if (call.skipReason != null) {
            call.result = "{\"status\":\"SKIPPED\",\"executed\":false,\"reason\":\"" + call.skipReason + "\"}";
            return call.result;
        }
        String result;
        try {
            result = call.run(false, () -> Objects.requireNonNull(toolRegistry.execute(call.name, call.arguments)));
        } catch (RuntimeException e) {
            if (e instanceof CancellationException || Thread.currentThread().isInterrupted()) throw e;
            result = "{\"error\":\"TOOL_FAILED\"}";
            call.result = result;
        }
        guard.remember(result);
        return result;
    }

    private String finishWithEvidence(AgentTrace trace, ExecutionBudget budget,
                                      List<FinalSynthesis.Observation> evidence, String reason) {
        trace.retrievalStopReason = reason;
        var request = FinalSynthesis.build(trace.question, evidence);
        var admission = budget.beginModel(FINAL);
        if (admission != ALLOW) {
            trace.finalFailure = admission.name();
        } else {
            try {
                var response = trace.model(FINAL, budget, () -> langChainClient.chat(request));
                if (completeAnswer(response)) return trace.finish("ANSWER", response.aiMessage().text());
                trace.rounds.getLast().calls.forEach(call -> call.skipReason = "FINAL_TOOLS_DISABLED");
                trace.finalFailure = response.aiMessage().hasToolExecutionRequests()
                        ? "FINAL_TOOLS_DISABLED" : response.finishReason() == FinishReason.LENGTH
                        ? "LENGTH" : "INVALID_FINAL_RESPONSE";
            } catch (RuntimeException e) {
                if (e instanceof CancellationException || Thread.currentThread().isInterrupted()) throw e;
                trace.finalFailure = e.getClass().getName();
            }
        }
        return trace.finish("DEGRADED", "本次未能完成回答，请缩小问题范围或稍后重试。");
    }
}
