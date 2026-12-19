package com.spire.agent.service;

import com.spire.agent.client.LangChainClient;
import com.spire.agent.tool.ToolRegistry;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AgentBudgetIntegrationTests {
    private final LangChainClient client = mock(LangChainClient.class);
    private final ToolRegistry tools = mock(ToolRegistry.class);

    private AgentService agent(int models, int rounds, int calls, int perRound) {
        when(tools.specifications()).thenReturn(List.of(ToolSpecification.builder().name("lookup").build()));
        return new AgentService(client, tools, new ExecutionBudget.Limits(models, rounds, calls, perRound));
    }

    private static ChatResponse batch(String... ids) {
        return toolBatch("lookup", ids);
    }

    private static ChatResponse toolBatch(String name, String... ids) {
        var requests = Arrays.stream(ids).map(id -> ToolExecutionRequest.builder()
                .name(name).id(id).arguments("{}").build()).toList();
        return ChatResponse.builder().finishReason(FinishReason.TOOL_EXECUTION)
                .aiMessage(AiMessage.from(requests)).tokenUsage(new TokenUsage(12, 4)).build();
    }

    private static ChatResponse done() {
        return ChatResponse.builder().finishReason(FinishReason.STOP).aiMessage(AiMessage.from("ok")).build();
    }

    private List<ChatRequest> requests(int count) {
        var capture = ArgumentCaptor.forClass(ChatRequest.class);
        verify(client, times(count)).chat(capture.capture());
        return capture.getAllValues();
    }

    @Test
    void partialBatchPairsEveryIdAndCountsFailedDispatches() {
        when(client.chat(any())).thenReturn(batch("a", "b", "c", "d"), done());
        when(tools.execute("lookup", "{}")).thenThrow(new IllegalStateException("private"))
                .thenReturn("evidence");
        var trace = agent(5, 4, 9, 2).chatWithTrace("question");
        assertThat(trace.budgetUsed).isEqualTo(new ExecutionBudget.Snapshot(2, 1, 2, 2, 0));
        assertThat(trace.rounds.getFirst().calls).extracting(c -> c.status)
                .containsExactly("FAILED", "EXECUTED", "SKIPPED", "SKIPPED");
        verify(tools, times(2)).execute("lookup", "{}");
        var results = requests(2).getLast().messages().stream()
                .filter(ToolExecutionResultMessage.class::isInstance)
                .map(ToolExecutionResultMessage.class::cast).toList();
        assertThat(results).extracting(ToolExecutionResultMessage::id).containsExactly("a", "b", "c", "d");
        assertThat(results.getFirst().text()).contains("TOOL_FAILED").doesNotContain("private");
        assertThat(results.get(1).text()).isEqualTo("evidence");
        assertThat(results.subList(2, 4)).allMatch(r -> r.text().contains("PER_ROUND_CAP"));
    }

    @Test
    void totalCapForcesCleanFinalWithEvidenceAndFreshBudgetOnNextChat() {
        var agent = agent(5, 4, 3, 2);
        when(client.chat(any())).thenReturn(batch("a", "b"), batch("c", "d"), done(), done());
        when(tools.execute("lookup", "{}")).thenReturn("alpha", "beta", "gamma");
        var trace = agent.chatWithTrace("original");
        assertThat(trace.retrievalStopReason).isEqualTo("TOTAL_CALL_CAP");
        assertThat(trace.reason).isEqualTo("ANSWER");
        assertThat(trace.toolCalls).isEqualTo(3);
        var lastBatch = trace.rounds.get(1);
        assertThat(lastBatch.batchCommitted).isTrue();
        assertThat(lastBatch.calls).extracting(c -> c.id, c -> c.status)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("c", "EXECUTED"),
                        org.assertj.core.groups.Tuple.tuple("d", "SKIPPED"));
        assertThat(lastBatch.calls.getLast().skipReason).isEqualTo("TOTAL_CALL_CAP");
        assertThat(trace.rounds).extracting(r -> r.phase).containsExactly("ASK", "ASK", "FINAL");
        assertThat(trace.budgetUsed).isEqualTo(new ExecutionBudget.Snapshot(3, 2, 3, 1, 1));
        verify(tools, times(3)).execute("lookup", "{}");
        var next = agent.chatWithTrace("next");
        assertThat(next.requestId).isNotEqualTo(trace.requestId);
        assertThat(next.totalTokens).isNull();
        assertThat(next.budgetUsed).isEqualTo(new ExecutionBudget.Snapshot(1, 0, 0, 0, 0));
        var sent = requests(4);
        var last = sent.get(2);
        assertThat(last.toolSpecifications()).isNullOrEmpty();
        assertThat(last.messages()).hasSize(2);
        assertThat(((SystemMessage) last.messages().getFirst()).text())
                .doesNotContain("alpha", "beta", "gamma", "TOTAL_CALL_CAP");
        assertThat(((UserMessage) last.messages().getLast()).singleText())
                .contains("original", "alpha", "beta", "gamma", "TOTAL_CALL_CAP");
        assertThat(sent.getLast().toolSpecifications()).hasSize(1);
    }

    @Test
    void reuseAndGuardStopConsumeRoundsButOnlyOneExecution() {
        var agent = agent(5, 4, 2, 1);
        when(tools.specifications()).thenReturn(List.of(ToolSpecification.builder().name("search_cards").build()));
        when(tools.execute("search_cards", "{}")).thenReturn("[{\"id\":\"BASH\"}]");
        when(client.chat(any())).thenReturn(toolBatch("search_cards", "a"),
                toolBatch("search_cards", "b"), toolBatch("search_cards", "c"), ChatResponse.builder()
                        .finishReason(FinishReason.STOP).aiMessage(AiMessage.from("ok"))
                        .tokenUsage(new TokenUsage(3, 2)).build());
        var trace = agent.chatWithTrace("question");
        assertThat(trace.retrievalStopReason).isEqualTo("REPEAT_STOP");
        assertThat(trace.reason).isEqualTo("ANSWER");
        assertThat(trace.totalTokens).isEqualTo(53);
        assertThat(trace.rounds.subList(0, 3)).extracting(r -> r.calls.getFirst().status)
                .containsExactly("EXECUTED", "REUSED", "SKIPPED");
        assertThat(trace.budgetUsed).isEqualTo(new ExecutionBudget.Snapshot(4, 3, 1, 0, 1));
        assertThat(trace.rounds.getLast().budgetAtDispatch).isEqualTo(trace.budgetUsed);
        assertThat(trace.rounds.subList(0, 3)).allMatch(r -> r.batchCommitted);
        var skipped = trace.rounds.get(2).calls.getFirst();
        assertThat(skipped.id).isEqualTo("c");
        assertThat(skipped.result).contains("SKIPPED", "REPEAT_STOP");
        verify(tools, times(1)).execute(anyString(), anyString());
        assertThat(requests(4).getLast().toolSpecifications()).isNullOrEmpty();
    }

    @Test
    void truncatedFinalNeverBecomesAnAnswerOrRetries() {
        when(client.chat(any())).thenReturn(ChatResponse.builder()
                .finishReason(FinishReason.LENGTH).aiMessage(AiMessage.from("partial")).build());
        var trace = agent(5, 0, 9, 4).chatWithTrace("question");
        assertThat(trace.reason).isEqualTo("DEGRADED");
        assertThat(trace.answer).doesNotContain("partial");
        assertThat(trace.finalFailure).isEqualTo("LENGTH");
        assertThat(trace.budgetUsed.finalAttempts()).isOne();
        verify(client, times(1)).chat(any());
        verifyNoInteractions(tools);
    }

    @Test
    void finalCannotDispatchEvenWhenModelRequestsTools() {
        when(client.chat(any())).thenReturn(batch("a"), batch("forbidden"));
        when(tools.execute("lookup", "{}")).thenReturn("ok");
        var trace = agent(2, 4, 9, 4).chatWithTrace("question");
        assertThat(trace.retrievalStopReason).isEqualTo("FINAL_SLOT");
        assertThat(trace.reason).isEqualTo("DEGRADED");
        assertThat(trace.finalFailure).isEqualTo("FINAL_TOOLS_DISABLED");
        assertThat(trace.rounds.getLast().calls.getFirst().status).isEqualTo("SKIPPED");
        verify(tools, times(1)).execute(anyString(), anyString());
        assertThat(requests(2).getLast().toolSpecifications()).isNullOrEmpty();
    }

    @Test
    void malformedAndTruncatedBatchesAreNeverDispatched() {
        var truncated = ChatResponse.builder().finishReason(FinishReason.LENGTH)
                .aiMessage(batch("partial").aiMessage()).build();
        when(client.chat(any())).thenReturn(batch("duplicate", "duplicate"), done(), truncated, done());
        var agent = agent(5, 4, 9, 4);
        for (var reason : List.of("INVALID_RESPONSE", "LENGTH")) {
            var trace = agent.chatWithTrace("question");
            assertThat(trace.retrievalStopReason).isEqualTo(reason);
            assertThat(trace.rounds.getFirst().batchCommitted).isFalse();
            assertThat(trace.budgetUsed).isEqualTo(new ExecutionBudget.Snapshot(2, 0, 0, 0, 1));
        }
        verify(tools, never()).execute(anyString(), anyString());
    }

    @Test
    void failedFinalIsChargedOnceWithoutRetryOrToolAccess() {
        when(client.chat(any())).thenThrow(new IllegalStateException("private"));
        var trace = agent(1, 4, 9, 4).chatWithTrace("question");
        assertThat(trace.reason).isEqualTo("DEGRADED");
        assertThat(trace.answer).doesNotContain("private");
        assertThat(trace.budgetUsed).isEqualTo(new ExecutionBudget.Snapshot(1, 0, 0, 0, 1));
        var request = requests(1).getFirst();
        assertThat(request.toolSpecifications()).isNullOrEmpty();
        assertThat(((UserMessage) request.messages().getLast()).singleText()).contains("question");
        verifyNoInteractions(tools);
    }
}
