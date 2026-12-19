package com.spire.agent.service;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.util.*;
import java.util.function.Supplier;

public final class AgentTrace {
    public final String requestId = UUID.randomUUID().toString();
    public final long startedAt = System.currentTimeMillis();
    public final String question;
    public final List<Round> rounds = new ArrayList<>();
    public int toolCalls;
    public ExecutionBudget.Snapshot budgetUsed;
    public String retrievalStopReason, finalFailure;
    public Integer totalTokens = 0;
    public double elapsedMs;
    public String reason = "ERROR";
    public String answer;
    public String error;

    AgentTrace(String question) { this.question = question; }

    static double millis(long start) { return (System.nanoTime() - start) / 1e6; }

    public static final class Round {
        public ExecutionBudget.Snapshot budgetAtDispatch;
        public boolean batchCommitted;
        public double modelMs;
        public String phase, text, finishReason;
        public Integer inputTokens, outputTokens, totalTokens;
        public final List<Call> calls = new ArrayList<>();
    }

    public static final class Call {
        public final String id, name, arguments;
        public String status = "SKIPPED";
        public String result, skipReason;
        public double elapsedMs;

        Call(ToolExecutionRequest request) {
            id = request.id();
            name = request.name();
            arguments = request.arguments();
        }

        String run(boolean reuse, Supplier<String> execute) {
            long start = System.nanoTime();
            status = "FAILED";
            try {
                result = execute.get();
                status = reuse ? "REUSED" : "EXECUTED";
                return result;
            } finally {
                elapsedMs = millis(start);
            }
        }
    }

    ChatResponse model(ExecutionBudget.Phase phase, ExecutionBudget budget, Supplier<ChatResponse> execute) {
        Round round = new Round();
        round.phase = phase.name();
        round.budgetAtDispatch = budget.snapshot();
        rounds.add(round);
        long start = System.nanoTime();
        ChatResponse response;
        try {
            response = execute.get();
        } catch (RuntimeException e) {
            totalTokens = null;
            throw e;
        } finally {
            round.modelMs = millis(start);
        }
        var usage = response.tokenUsage();
        if (usage != null) {
            round.inputTokens = usage.inputTokenCount();
            round.outputTokens = usage.outputTokenCount();
            round.totalTokens = usage.totalTokenCount();
        }
        if (round.totalTokens == null) totalTokens = null;
        else if (totalTokens != null) totalTokens += round.totalTokens;
        round.text = response.aiMessage().text();
        round.finishReason = Objects.toString(response.finishReason(), null);
        response.aiMessage().toolExecutionRequests().forEach(req -> round.calls.add(new Call(req)));
        return response;
    }

    String finish(String reason, String answer) {
        this.reason = reason;
        this.answer = answer;
        return answer;
    }
}
