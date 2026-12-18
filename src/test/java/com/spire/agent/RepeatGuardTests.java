package com.spire.agent;

import com.spire.agent.client.LangChainClient;
import com.spire.agent.service.AgentService;
import com.spire.agent.tool.CardDetailTool;
import com.spire.agent.tool.CardSearchTool;
import com.spire.agent.tool.ToolRegistry;
import dev.langchain4j.agent.tool.ToolSpecification;
import org.junit.jupiter.api.BeforeEach;
import java.util.List;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class RepeatGuardTests {
    private static final String DASH = "{\"gameCode\":\"STS1\",\"externalId\":\"DASH\",\"locale\":\"zh\"}";
    private static final String REORDERED = "{ \"locale\":\"zh\", \"externalId\":\"DASH\", \"gameCode\":\"STS1\" }";
    private static final String BASH = DASH.replace("DASH", "BASH");
    private static final String OK = "{\"found\":true,\"card\":{\"externalId\":\"DASH\"}}";
    private static final String MISS = "{\"found\":false}";
    private static final String QUERY = "{\"gameCode\":\"STS1\",\"locale\":\"zh\",\"keyword\":\"冲刺\"}";

    private final LangChainClient client = mock(LangChainClient.class);
    private final CardDetailTool detail = mock(CardDetailTool.class);
    private final CardSearchTool search = mock(CardSearchTool.class);
    private AgentService agent;

    @BeforeEach
    void configureTools() {
        when(search.specification()).thenReturn(ToolSpecification.builder().name("search_cards").build());
        when(detail.specification()).thenReturn(ToolSpecification.builder().name("get_card").build());
        agent = new AgentService(client, new ToolRegistry(List.of(search, detail)));
    }

    private static ToolExecutionRequest call(String id, String args) {
        return ToolExecutionRequest.builder().id(id).name("get_card").arguments(args).build();
    }

    private static ChatResponse ask(String id, String args) {
        return answer(AiMessage.from(call(id, args)));
    }

    private static ChatResponse answer(AiMessage msg) {
        return ChatResponse.builder().aiMessage(msg).build();
    }

    private static ChatResponse done() {
        return answer(AiMessage.from("done"));
    }

    @Test
    void reorderedKeysReuseDataButKeepTheNewCallId() {
        when(detail.execute(anyString())).thenReturn(OK);
        when(client.chat(any(ChatRequest.class))).thenReturn(ask("a", DASH), ask("b", REORDERED), done());
        assertThat(agent.chat("test")).isEqualTo("done");
        verify(detail, times(1)).execute(anyString());
        var capture = ArgumentCaptor.forClass(ChatRequest.class);
        verify(client, times(3)).chat(capture.capture());
        var results = capture.getValue().messages().stream()
                .filter(ToolExecutionResultMessage.class::isInstance)
                .map(ToolExecutionResultMessage.class::cast).toList();
        assertThat(results).extracting(ToolExecutionResultMessage::id).containsExactly("a", "b");
        assertThat(results).extracting(ToolExecutionResultMessage::text).containsExactly(OK, OK);
    }

    @Test
    void thirdConsecutiveRequestStopsWithoutAFourthModelCall() {
        when(detail.execute(anyString())).thenReturn(OK);
        when(client.chat(any(ChatRequest.class))).thenReturn(ask("a", DASH), ask("b", DASH),
                ask("c", REORDERED), done());
        assertThat(agent.chat("test")).contains("停止重复调用");
        verify(detail, times(1)).execute(anyString());
        verify(client, times(3)).chat(any(ChatRequest.class));
    }

    @Test
    void changesResetTheStreakIncludingReturningToAnEarlierCard() {
        when(detail.execute(anyString())).thenReturn(OK, MISS, OK);
        when(client.chat(any(ChatRequest.class))).thenReturn(ask("a", DASH), ask("b", BASH),
                ask("c", DASH), done());
        assertThat(agent.chat("test")).isEqualTo("done");
        verify(detail, times(3)).execute(anyString());
    }

    @Test
    void newChatHasItsOwnHistory() {
        when(detail.execute(anyString())).thenReturn(OK);
        when(client.chat(any(ChatRequest.class))).thenReturn(ask("a", DASH), done(), ask("b", DASH), done());
        assertThat(agent.chat("first")).isEqualTo("done");
        assertThat(agent.chat("second")).isEqualTo("done");
        verify(detail, times(2)).execute(anyString());
    }

    @Test
    void errorsAreNotCached() {
        when(detail.execute(anyString())).thenReturn("{\"error\":\"INVALID_ARGUMENT\"}");
        when(client.chat(any(ChatRequest.class))).thenReturn(ask("a", "{}"), ask("b", "{}"),
                ask("c", "{}"), done());
        assertThat(agent.chat("test")).isEqualTo("done");
        verify(detail, times(3)).execute(anyString());
    }

    @Test
    void batchDoesNotCountAsRepeatedRoundsAndClearsHistory() {
        when(detail.execute(anyString())).thenReturn(OK);
        var batch = answer(AiMessage.from(call("x", DASH), call("y", DASH)));
        when(client.chat(any(ChatRequest.class))).thenReturn(ask("a", DASH), batch, ask("b", DASH), done());
        assertThat(agent.chat("test")).isEqualTo("done");
        verify(detail, times(4)).execute(anyString());
    }

    @Test
    void anEmptySearchIsStillAValidResult() {
        when(search.execute(anyString())).thenReturn("[]");
        var first = ToolExecutionRequest.builder().id("s1").name("search_cards").arguments(QUERY).build();
        var second = ToolExecutionRequest.builder().id("s2").name("search_cards").arguments(QUERY).build();
        when(client.chat(any(ChatRequest.class))).thenReturn(answer(AiMessage.from(first)),
                answer(AiMessage.from(second)), done());
        assertThat(agent.chat("test")).isEqualTo("done");
        verify(search, times(1)).execute(anyString());
    }

    @Test
    void distinctCallsStillReachTheGlobalRoundLimit() {
        when(detail.execute(anyString())).thenReturn(MISS);
        when(client.chat(any(ChatRequest.class))).thenReturn(ask("1", DASH), ask("2", BASH),
                ask("3", DASH), ask("4", BASH), ask("5", DASH), ask("6", BASH));
        assertThat(agent.chat("test")).contains("上限");
        verify(detail, times(5)).execute(anyString());
        verify(client, times(6)).chat(any(ChatRequest.class));
    }
}
