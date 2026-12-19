package com.spire.agent;

import com.spire.agent.client.LangChainClient;
import com.spire.agent.model.CardPage;
import com.spire.agent.service.AgentService;
import com.spire.agent.service.CardService;
import com.spire.agent.tool.*;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ToolRegistryTests {
    private final CardService cards = mock(CardService.class);
    private final ObjectMapper json = new ObjectMapper();
    private final CardFilterTool filter = new CardFilterTool(cards, json);

    @Test void rejectsDuplicateNamesAtConstruction() {
        assertThatThrownBy(() -> new ToolRegistry(List.of(filter, new CardFilterTool(cards, json))))
                .isInstanceOfAny(IllegalArgumentException.class, IllegalStateException.class);
    }

    @Test void unknownToolReturnsAnExplicitError() {
        var registry = new ToolRegistry(List.of(filter));
        assertThat(json.readTree(registry.execute("unknown", "{}")).path("error").stringValue())
                .isEqualTo("UNKNOWN_TOOL");
        verifyNoInteractions(cards);
    }

    @Test void anUnrelatedToolCanBeRegisteredWithoutChangingTheRegistry() {
        AgentTool echo = new AgentTool() {
            public ToolSpecification specification() {
                return ToolSpecification.builder().name("echo_test").description("test").build();
            }
            public String execute(String arguments) { return arguments; }
        };
        var registry = new ToolRegistry(List.of(echo));
        assertThat(registry.specifications()).extracting(ToolSpecification::name).containsExactly("echo_test");
        assertThat(registry.execute("echo_test", "{\"n\":2}")).isEqualTo("{\"n\":2}");
    }

    @Test void filterCallGoesThroughTheLoopAndPreservesCallId() {
        var registry = new ToolRegistry(List.of(
                new CardSearchTool(cards, json), new CardDetailTool(cards, json), filter));
        var client = mock(LangChainClient.class);
        var call = ToolExecutionRequest.builder().name("filter_cards").id("f1").arguments("""
                {"gameCode":"STS1","locale":"zh","color":"ironclad","cardType":"Attack","costMin":1,"costMax":1,"limit":1}
                """).build();
        when(cards.filterCards(eq("STS1"), eq("zh"), any())).thenReturn(
                new CardPage("STS1", "zh", 15, 1, 0, true, List.of(
                        new CardPage.Item("BODY_SLAM", "Body Slam", "en", "ironclad",
                                "Attack", "Common", "Enemy", 1, null))));
        when(client.chat(any(ChatRequest.class))).thenReturn(
                ChatResponse.builder().finishReason(FinishReason.TOOL_EXECUTION).aiMessage(AiMessage.from(call)).build(),
                ChatResponse.builder().finishReason(FinishReason.STOP).aiMessage(AiMessage.from("15")).build());
        assertThat(new AgentService(client, registry).chat("count")).isEqualTo("15");
        verify(cards).filterCards(eq("STS1"), eq("zh"), argThat(f ->
                "ironclad".equals(f.color()) && "Attack".equals(f.cardType())
                && f.costMin() == 1 && f.costMax() == 1));
        var requests = ArgumentCaptor.forClass(ChatRequest.class);
        verify(client, times(2)).chat(requests.capture());
        for (var request : requests.getAllValues()) {
            assertThat(request.toolSpecifications()).extracting(ToolSpecification::name)
                    .containsExactlyInAnyOrder("get_card", "search_cards", "filter_cards");
        }
        var result = (ToolExecutionResultMessage) requests.getValue().messages().getLast();
        assertThat(result.id()).isEqualTo("f1");
        assertThat(json.readTree(result.text()).get("total").intValue()).isEqualTo(15);
    }
}
