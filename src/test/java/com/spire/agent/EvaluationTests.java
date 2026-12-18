package com.spire.agent;

import com.spire.agent.service.AgentService;
import com.spire.agent.service.AgentTrace;
import com.spire.agent.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JsonNode;

import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class EvaluationTests {
    @Autowired ToolRegistry tools;
    @Autowired AgentService agent;
    private final ObjectMapper json = new ObjectMapper();

    record Case(String key, String gameCode, String tool, String keyword, String id,
                String question, List<String> checks) {
        boolean matches(String answer) {
            return answer != null && checks.stream().allMatch(regex ->
                    Pattern.compile(regex, Pattern.CASE_INSENSITIVE).matcher(answer).find());
        }
    }

    private Case[] cases() {
        return json.readValue(Path.of(System.getProperty("eval.cases", "src/test/resources/eval.json")).toFile(), Case[].class);
    }

    @Test
    @EnabledIfSystemProperty(named = "spire.archive", matches = ".+")
    void verifyArchive() {
        for (Case c : cases()) {
            for (String locale : List.of("zh", "en")) {
                var args = Map.of("gameCode", c.gameCode, "locale", locale, "keyword", c.keyword);
                var hits = json.readTree(tools.execute(c.tool, json.writeValueAsString(args)));
                assertThat(hits.at("/0/source/id").asString("")).as(c.key).isEqualTo(c.id);
                assertThat(hits.at("/0/exactName").asBoolean()).isTrue();
                assertThat(hits.at("/0/zh").isObject()).isTrue();
                assertThat(c.matches(hits.get(0).toString())).as(c.key).isTrue();
            }
        }
    }

    record Score(boolean toolOk, boolean answerOk, double ms, int calls, Integer tokens,
                 AgentTrace trace, String error) {
        boolean passed() { return toolOk && answerOk && error == null; }
    }

    private Score evaluate(Case c) {
        long start = System.nanoTime();
        try {
            var trace = agent.chatWithTrace(c.question);
            boolean selected = trace.rounds.stream().flatMap(r -> r.calls.stream())
                    .filter(call -> "EXECUTED".equals(call.status) && c.tool.equals(call.name))
                    .anyMatch(call -> {
                        var result = json.readTree(call.result);
                        return result.isArray() && result.valueStream().anyMatch(hit ->
                                c.id.equals(hit.at("/source/id").asString("")))
                                && c.gameCode.equalsIgnoreCase(json.readTree(call.arguments).path("gameCode").asString(""));
                    });
            return new Score(selected, "ANSWER".equals(trace.reason) && c.matches(trace.answer),
                    trace.elapsedMs, trace.toolCalls, trace.totalTokens, trace, null);
        } catch (RuntimeException e) {
            return new Score(false, false, (System.nanoTime() - start) / 1e6, 0, null, null, e.getClass().getName());
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "eval.live", matches = "true")
    void benchmark() throws Exception {
        var scores = new LinkedHashMap<String, Score>();
        for (Case c : cases()) {
            if (scores.containsKey(c.key)) throw new IllegalArgumentException(c.key);
            scores.put(c.key, evaluate(c));
        }
        var rows = scores.values();
        assertThat(rows).isNotEmpty();
        double[] times = rows.stream().mapToDouble(Score::ms).sorted().toArray();
        var summary = Map.of("count", rows.size(), "passed", rows.stream().filter(Score::passed).count(),
                "toolOk", rows.stream().filter(Score::toolOk).count(),
                "answerOk", rows.stream().filter(Score::answerOk).count(),
                "avgMs", Arrays.stream(times).average().orElseThrow(),
                "p95Ms", times[(int)Math.ceil(times.length * .95) - 1],
                "calls", rows.stream().mapToInt(Score::calls).sum(),
                "knownTokens", rows.stream().map(Score::tokens).filter(Objects::nonNull).mapToLong(i -> i).sum(),
                "unknownUsage", rows.stream().filter(s -> s.tokens == null).count());
        var report = json.createObjectNode();
        report.set("summary", json.valueToTree(summary));
        report.set("scores", json.valueToTree(scores));
        String baseline = System.getProperty("eval.baseline");
        if (baseline != null) {
            var previous = json.readTree(Path.of(baseline).toFile());
            report.set("previousSummary", previous.get("summary"));
            report.set("changes", compare(previous.path("scores"), scores));
        }
        var output = Path.of(System.getProperty("eval.out", "target/eval.json"));
        Files.createDirectories(output.toAbsolutePath().getParent());
        json.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), report);
        System.out.println(summary);
        assertThat(rows).allMatch(Score::passed);
    }

    private JsonNode compare(JsonNode previous, Map<String, Score> scores) {
        if (!previous.isObject()) throw new IllegalArgumentException("Invalid baseline scores");
        var changes = json.createObjectNode();
        scores.forEach((key, current) -> {
            var old = previous.path(key);
            if (old.isMissingNode()) {
                changes.put(key, "NEW");
                return;
            }
            boolean passed = old.path("toolOk").asBoolean() && old.path("answerOk").asBoolean();
            if (passed != current.passed()) changes.put(key, current.passed() ? "FIXED" : "REGRESSION");
        });
        previous.propertyNames().stream().filter(key -> !scores.containsKey(key))
                .forEach(key -> changes.put(key, "REMOVED"));
        return changes;
    }

    @Test
    void comparesByStableKeyAndChecksAllFacts() {
        var good = new Score(true, true, 1, 1, 12, null, null);
        var bad = new Score(false, true, 1, 0, 5, null, null);
        JsonNode old = json.valueToTree(Map.of("a", good, "b", bad, "c", good));
        var changes = compare(old, Map.of("a", bad, "b", good, "d", good));
        assertThat(changes.path("a").asString()).isEqualTo("REGRESSION");
        assertThat(changes.path("b").asString()).isEqualTo("FIXED");
        assertThat(changes.path("c").asString()).isEqualTo("REMOVED");
        assertThat(changes.path("d").asString()).isEqualTo("NEW");
        var example = new Case("test", "STS2", "search_relics", "赤牛", "AKABEKO",
                "效果？", List.of("8", "活力"));
        assertThat(example.matches("获得8点活力")).isTrue();
        assertThat(example.matches("获得8点力量")).isFalse();
    }
}
