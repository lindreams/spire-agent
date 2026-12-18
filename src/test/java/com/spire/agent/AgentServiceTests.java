package com.spire.agent;

import com.spire.agent.client.LangChainClient;
import com.spire.agent.service.AgentService;
import com.spire.agent.tool.CardDetailTool;
import com.spire.agent.tool.ToolRegistry;
import java.util.List;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@SpringBootTest
class AgentServiceTests {
    @Autowired ToolRegistry registry;
    private final LangChainClient client = mock(LangChainClient.class);

    private static ChatResponse response(AiMessage message) {
        return ChatResponse.builder().aiMessage(message).build();
    }

    private static ToolExecutionRequest request(String id, String name, String args) {
        return ToolExecutionRequest.builder().id(id).name(name).arguments(args).build();
    }

    @Test
    void registersAllToolsAndPreservesParallelCallHistory() {
        var calls = AiMessage.from(
                request("s1", "search_cards", """
                        {"gameCode":"STS1","locale":"zh","keyword":"冲刺"}
                        """),
                request("d1", "get_card", """
                        {"gameCode":"STS1","locale":"zh","externalId":"BASH"}
                        """));
        when(client.chat(any(ChatRequest.class))).thenReturn(response(calls), response(AiMessage.from("done")));
        assertThat(new AgentService(client, registry).chat("test")).isEqualTo("done");

        var requests = ArgumentCaptor.forClass(ChatRequest.class);
        verify(client, times(2)).chat(requests.capture());
        for (var req : requests.getAllValues()) {
            assertThat(req.toolSpecifications()).extracting(ToolSpecification::name)
                    .containsExactlyInAnyOrder("search_cards", "get_card", "filter_cards",
                            "search_relics", "search_potions", "search_monsters", "search_events", "search_keywords");
        }
        var messages = requests.getValue().messages();
        assertThat(messages).hasSize(5);
        assertThat(messages.get(2)).isSameAs(calls);
        var first = (ToolExecutionResultMessage) messages.get(3);
        assertThat(first.id()).isEqualTo("s1");
        assertThat(first.toolName()).isEqualTo("search_cards");
        assertThat(first.text()).contains("DASH", "冲刺");
        var second = (ToolExecutionResultMessage) messages.get(4);
        assertThat(second.id()).isEqualTo("d1");
        assertThat(second.toolName()).isEqualTo("get_card");
        assertThat(second.text()).contains("BASH", "痛击");
    }

    @Test
    void stopsAfterFiveToolRounds() {
        var different = mock(CardDetailTool.class);
        when(different.specification()).thenReturn(ToolSpecification.builder().name("get_card").build());
        when(different.execute(anyString())).thenReturn("{\"found\":false}");
        var sequence = new java.util.concurrent.atomic.AtomicInteger();
        when(client.chat(any(ChatRequest.class))).thenAnswer(invocation -> {
            int n = sequence.incrementAndGet();
            String args = "{\"gameCode\":\"STS1\",\"locale\":\"zh\",\"externalId\":\"CARD_" + n + "\"}";
            return response(AiMessage.from(request("id" + n, "get_card", args)));
        });
        assertThat(new AgentService(client, new ToolRegistry(List.of(different))).chat("test")).contains("上限");
        verify(different, times(5)).execute(anyString());
        verify(client, times(6)).chat(any(ChatRequest.class));
    }

    @Test
    void tracesUsageReuseAndSkippedCallsPerRequest() {
        var tools = mock(ToolRegistry.class);
        when(tools.specifications()).thenReturn(registry.specifications());
        when(tools.execute("search_cards", "{}")).thenReturn("[]");
        var repeated = ChatResponse.builder()
                .aiMessage(AiMessage.from(request("one", "search_cards", "{}")))
                .tokenUsage(new dev.langchain4j.model.output.TokenUsage(12, 4)).build();
        when(client.chat(any(ChatRequest.class))).thenReturn(repeated, repeated, repeated,
                response(AiMessage.from("done")));
        var service = new AgentService(client, tools);
        var trace = service.chatWithTrace("first");
        assertThat(trace.reason).isEqualTo("REPEAT_LIMIT");
        assertThat(trace.totalTokens).isEqualTo(48);
        assertThat(trace.toolCalls).isOne();
        assertThat(trace.rounds).extracting(r -> r.calls.getFirst().status)
                .containsExactly("EXECUTED", "REUSED", "SKIPPED");
        var next = service.chatWithTrace("second");
        assertThat(next.requestId).isNotEqualTo(trace.requestId);
        assertThat(next.totalTokens).isNull();
        assertThat(next.toolCalls).isZero();
        assertThat(next.reason).isEqualTo("ANSWER");
    }

    @Test
    void archiveRejectsInvalidQueriesBeforeOpeningFiles() {
        for (String args : List.of("{", "[]", "{}", """
                {"gameCode":"../sts1","locale":"zh","keyword":"锚"}
                """, """
                {"gameCode":"STS2","locale":"en","keyword":123}
                """)) {
            assertThat(registry.execute("search_relics", args)).contains("INVALID_ARGUMENT");
        }
    }
}
