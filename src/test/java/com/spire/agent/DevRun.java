package com.spire.agent;

import com.spire.agent.service.AgentTrace;
import com.spire.agent.tool.ToolRegistry;
import dev.langchain4j.agent.tool.ToolSpecification;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.*;
import java.security.*;
import java.time.Instant;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Execution only. The grader lives in a separate process and never supplies model inputs. */
final class DevRun {
    static final ObjectMapper JSON = new ObjectMapper();
    static final Path QUESTIONS = Path.of("eval/dev-v1/questions.jsonl");

    interface Session {
        AgentTrace ask(String message);
    }

    interface Adapter {
        Session open(FixtureRegistry registry);
        default boolean supportsHistory() { return false; }
    }

    static final class FixtureRegistry extends ToolRegistry {
        private final ToolRegistry real;
        private final JsonNode fixture;
        int injections;

        FixtureRegistry(ToolRegistry real, JsonNode fixture) {
            super(List.of());
            this.real = real;
            this.fixture = fixture;
        }

        boolean hasFixture() { return fixture.isObject(); }

        @Override public List<ToolSpecification> specifications() { return real.specifications(); }

        @Override public String execute(String name, String arguments) {
            if (name.equals(fixture.path("tool").asString("")) && arguments != null) {
                JsonNode args;
                try { args = JSON.readTree(arguments); }
                catch (tools.jackson.core.JacksonException e) { return real.execute(name, arguments); }
                var match = fixture.path("match");
                var responses = fixture.path("responses");
                if (args != null && match.propertyNames().stream().allMatch(field ->
                        match.path(field).asString("").equalsIgnoreCase(args.path(field).asString("")))
                        && (injections < responses.size() || "last".equals(fixture.path("repeat").asString("")))) {
                    return responses.get(Math.min(injections++, responses.size() - 1)).toString();
                }
            }
            return real.execute(name, arguments);
        }
    }

    static List<JsonNode> select(byte[] data, String selection) {
        var tasks = new LinkedHashMap<String, JsonNode>();
        new String(data, UTF_8).lines().forEach(line -> {
            var q = JSON.readTree(line);
            String key = q.path("key").asString("");
            if (!key.matches("D(0[1-9]|[1-4][0-9]|50)") || tasks.put(key, q) != null
                    || !q.path("turns").isArray() || q.path("turns").isEmpty()
                    || q.path("turns").valueStream().anyMatch(t -> !t.isString() || t.stringValue().isBlank()))
                throw new IllegalArgumentException("Invalid question " + key);
        });
        if (tasks.size() != 50) throw new IllegalArgumentException("Expected dev-v1");
        if ("all".equals(selection)) return List.copyOf(tasks.values());
        var ids = List.of(selection.split(",", -1));
        if (ids.size() != new HashSet<>(ids).size() || !tasks.keySet().containsAll(ids))
            throw new IllegalArgumentException("Select unique keys explicitly with dev.keys");
        return ids.stream().map(tasks::get).toList();
    }

    static void run(Path file, String selection, Map<String, Object> config, ToolRegistry tools,
                    Adapter adapter) throws IOException, NoSuchAlgorithmException {
        byte[] data = Files.readAllBytes(QUESTIONS);
        var tasks = select(data, selection);
        var header = Map.of("format", "spire-dev-1", "runId", UUID.randomUUID().toString(),
                "started", Instant.now().toString(), "config", config, "history", adapter.supportsHistory(),
                "questionsSha", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)),
                "keys", tasks.stream().map(q -> q.get("key").stringValue()).toList());
        Files.createDirectories(file.toAbsolutePath().getParent());
        try (var out = Files.newBufferedWriter(file, UTF_8, StandardOpenOption.CREATE_NEW)) {
            out.write(JSON.writeValueAsString(header) + "\n");
            out.flush();
            for (var q : tasks) {
                var row = JSON.createObjectNode().put("key", q.get("key").stringValue());
                var traces = row.putArray("traces");
                var registry = new FixtureRegistry(tools, q.path("fixture"));
                if (q.get("turns").size() > 1 && !adapter.supportsHistory()) {
                    row.put("status", "UNSUPPORTED_HISTORY");
                } else {
                    long start = System.nanoTime();
                    try {
                        var session = adapter.open(registry);
                        row.put("status", "ANSWER");
                        for (var turn : q.get("turns")) {
                            var trace = session.ask(turn.stringValue());
                            traces.add(JSON.valueToTree(trace));
                            if (!"ANSWER".equals(trace.reason)) {
                                row.put("status", trace.reason);
                                break;
                            }
                        }
                        if (q.has("fixture") && registry.injections == 0 &&
                                "ANSWER".equals(row.path("status").asString("")))
                            row.put("status", "FIXTURE_NOT_TRIGGERED");
                    } catch (RuntimeException e) {
                        row.put("status", "ERROR").put("error", e.getClass().getName());
                        if (e instanceof TraceFailure failure) {
                            traces.add(failure.trace);
                            row.put("error", failure.getCause().getClass().getName());
                        }
                    }
                    row.put("wallMs", (System.nanoTime() - start) / 1e6);
                }
                row.put("injections", registry.injections);
                out.write(row + "\n");
                out.flush();
            }
        }
    }

    static final class TraceFailure extends RuntimeException {
        final JsonNode trace;
        TraceFailure(RuntimeException cause, JsonNode trace) {
            super(cause);
            this.trace = trace;
        }
    }
}
