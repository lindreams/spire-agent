package com.spire.agent;

import com.spire.agent.client.LangChainClient;
import com.spire.agent.service.AgentService;
import com.spire.agent.tool.ToolRegistry;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

import java.nio.file.*;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DevRunTests {
    @org.junit.jupiter.api.BeforeEach
    void requireLocalDataset() {
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isRegularFile(DevRun.QUESTIONS),
                "Local dev-v1 snapshot required");
    }

    @TempDir Path dir;
    private final ToolRegistry tools = new ToolRegistry(List.of());
    private final LangChainClient client = mock(LangChainClient.class);
    private Path output() { return dir.resolve("raw.jsonl"); }

    private List<JsonNode> rows() throws Exception {
        return Files.readAllLines(output()).stream().skip(1).map(DevRun.JSON::readTree).toList();
    }

    private static ChatResponse reply(AiMessage message) {
        return ChatResponse.builder().aiMessage(message)
                .finishReason(message.hasToolExecutionRequests() ? FinishReason.TOOL_EXECUTION : FinishReason.STOP)
                .tokenUsage(new TokenUsage(11, 3)).build();
    }

    @Test void allQuestionsOfflineNoHistoryNoHiddenContext() throws Exception {
        var inputs = new ArrayList<String>();
        when(client.chat(any())).thenAnswer(invocation -> {
            ChatRequest request = invocation.getArgument(0);
            assertThat(request.messages()).hasSize(2);
            inputs.add(((UserMessage)request.messages().getLast()).singleText());
            return reply(AiMessage.from("offline"));
        });
        DevRun.run(output(), "all", Map.of("offline", true), tools,
                reg -> new AgentService(client, reg)::chatWithTrace);
        var rows = rows();
        assertThat(rows).hasSize(50);
        assertThat(rows.stream().filter(r -> r.path("status").asString("").equals("UNSUPPORTED_HISTORY"))).hasSize(11);
        assertThat(rows.stream().filter(r -> r.path("status").asString("").equals("FIXTURE_NOT_TRIGGERED"))).hasSize(2);
        var expected = DevRun.select(Files.readAllBytes(DevRun.QUESTIONS), "all").stream()
                .filter(q -> q.get("turns").size() == 1).map(q -> q.at("/turns/0").stringValue()).toList();
        assertThat(inputs).containsExactlyElementsOf(expected);
        assertThat(rows.getFirst().at("/traces/0/totalTokens").asInt()).isEqualTo(14);
        assertThatThrownBy(() -> DevRun.run(output(), "D01", Map.of(), tools, r -> null))
                .isInstanceOf(FileAlreadyExistsException.class);
        if (Boolean.getBoolean("dev.exportMock")) {
            var sample = Path.of("target/dev-eval/offline-example/raw.jsonl");
            Files.createDirectories(sample.getParent());
            Files.copy(output(), sample, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Test void legacyProjectionStillMatchesTheSharedQuestions() throws Exception {
        var cases = DevRun.JSON.readValue(Path.of("eval/dev-v1/compat.json").toFile(), EvaluationTests.Case[].class);
        assertThat(cases).extracting(EvaluationTests.Case::key).containsExactly("D41", "D42");
        for (var c : cases) {
            var task = DevRun.select(Files.readAllBytes(DevRun.QUESTIONS), c.key()).getFirst();
            assertThat(c.question()).isEqualTo(task.at("/turns/0").stringValue());
            assertThat(c.matches("unrelated")).isFalse();
            assertThat(c.matches(c.key().equals("D41") ? "每场战斗开始时获得10点格挡" : "造成20点伤害")).isTrue();
        }
    }

    @Test void sessionAdapterReceivesSeparateTurnsAndResets() throws Exception {
        var sessions = new ArrayList<List<String>>();
        when(client.chat(any())).thenReturn(reply(AiMessage.from("offline")));
        DevRun.run(output(), "D31,D45", Map.of(), tools, new DevRun.Adapter() {
            public boolean supportsHistory() { return true; }
            public DevRun.Session open(DevRun.FixtureRegistry registry) {
                var history = new ArrayList<String>();
                sessions.add(history);
                return text -> {
                    history.add(text);
                    return new AgentService(client, registry).chatWithTrace(text);
                };
            }
        });
        assertThat(sessions).hasSize(2);
        var tasks = DevRun.select(Files.readAllBytes(DevRun.QUESTIONS), "D31,D45");
        for (int i = 0; i < 2; i++)
            assertThat(sessions.get(i)).containsExactlyElementsOf(tasks.get(i).get("turns")
                    .valueStream().map(JsonNode::stringValue).toList());
    }

    @Test void failureTraceSurvivesAndNextQuestionRuns() throws Exception {
        var request = ToolExecutionRequest.builder().name("search_potions").id("a")
                .arguments("{\"keyword\":\"Fire Potion\",\"gameCode\":\"STS1\",\"locale\":\"en\"}").build();
        when(client.chat(any())).thenReturn(reply(AiMessage.from(request)))
                .thenThrow(new IllegalStateException("private details"))
                .thenReturn(reply(AiMessage.from("next")));
        DevRun.run(output(), "D46,D50", Map.of(), tools,
                reg -> q -> DevLiveTests.capture(new AgentService(client, reg), q));
        var rows = rows();
        assertThat(rows.getFirst().get("status").stringValue()).isEqualTo("ERROR");
        assertThat(rows.getFirst().at("/traces/0/rounds/0/calls/0/result").stringValue()).contains("ARCHIVE_UNAVAILABLE");
        assertThat(rows.getFirst().at("/traces/0/totalTokens").isNull()).isTrue();
        assertThat(rows.getLast().at("/traces/0/answer").stringValue()).isEqualTo("next");
        assertThat(Files.readString(output())).doesNotContain("private details");
    }

    @Test void fixturesAreLocalAndSelectionFailsClosed() throws Exception {
        byte[] data = Files.readAllBytes(DevRun.QUESTIONS);
        for (String invalid : List.of("", "D51", "D01,D01", "D01,"))
            assertThatThrownBy(() -> DevRun.select(data, invalid)).isInstanceOf(IllegalArgumentException.class);
        for (var task : DevRun.select(data, "D46,D49")) {
            var fixture = task.get("fixture");
            var registry = new DevRun.FixtureRegistry(tools, fixture);
            String name = fixture.get("tool").stringValue();
            String args = fixture.get("match").toString();
            assertThat(registry.execute(name, "{}")).contains("UNKNOWN_TOOL");
            assertThat(registry.execute(name, args)).isEqualTo(fixture.at("/responses/0").toString());
            assertThat(registry.execute(name, args)).contains(name.equals("search_potions") ? "FIRE_POTION" : "UNKNOWN_TOOL");
        }
    }
}
