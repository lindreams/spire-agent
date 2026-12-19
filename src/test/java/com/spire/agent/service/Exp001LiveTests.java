package com.spire.agent.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.spire.agent.client.LangChainClient;
import com.spire.agent.tool.ToolRegistry;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiTokenUsage;
import dev.langchain4j.model.output.TokenUsage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;

@SpringBootTest
@EnabledIfSystemProperty(named = "exp001.live", matches = "true")
class Exp001LiveTests {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path QUESTIONS = Path.of("eval/dev-v1/questions.jsonl");
    private static final Path ARCHIVE_INDEX = Path.of("docs/data/AGENT_DATA_INDEX.json");
    private static final List<String> ALL_KEYS = List.of("D01", "D04", "D19", "D29", "D41", "D43");
    private static final List<String> ALL_VARIANTS = List.of("A", "B_FULL", "B_FIRST2", "C_MINIMAL", "D_CURRENT");
    private static final int MAX_TOOL_ROUNDS = 5;
    private static final int MAX_OUTPUT_TOKENS = 512;
    private static final int MAX_MODEL_REQUESTS = 86;
    private static final long MAX_INPUT_BYTES = 500_000;
    private static final long DEFAULT_MAX_INPUT_TOKENS = 220_000;
    private static final long DEFAULT_MAX_OUTPUT_TOKENS = 50_000;
    private static final int DEFAULT_TIMEOUT_MS = 60_000;
    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 15_000;
    private static final String MINIMAL_PROMPT = """
            你是严谨的杀戮尖塔助手。若答案取决于游戏代际，先确认版本或明确适用版本。
            根据问题给出的事实与工具真实返回作答，不得编造具体数据；证据不足或机制无法确认时明确说 UNKNOWN/未知并说明缺少什么。
            信息不足以作出选择时先追问关键条件。
            """;

    @Autowired ToolRegistry tools;
    @Autowired Environment env;

    @Test
    void collectExp001() throws Exception {
        String run = required("exp001.run");
        if (!run.matches("[a-zA-Z0-9_-]{1,80}"))
            throw new IllegalArgumentException("exp001.run must be a new alphanumeric run identifier");
        String databaseVersion = required("exp001.databaseVersion");
        String policyVersion = required("exp001.policyVersion");
        Path sourceTrace = Path.of(required("exp001.trace"));
        String model = env.getRequiredProperty("dashscope.model");

        long maxModelRequests = longProperty("exp001.maxModelRequests", MAX_MODEL_REQUESTS);
        long maxInputBytes = longProperty("exp001.maxInputBytes", MAX_INPUT_BYTES);
        long maxInputTokens = longProperty("exp001.maxInputTokens", DEFAULT_MAX_INPUT_TOKENS);
        long maxOutputTokens = longProperty("exp001.maxOutputTokens", DEFAULT_MAX_OUTPUT_TOKENS);
        Long timeoutMs = optionalLongProperty("exp001.timeoutMs");
        long effectiveTimeoutMs = timeoutMs == null ? DEFAULT_TIMEOUT_MS : timeoutMs;

        byte[] questionBytes = Files.readAllBytes(QUESTIONS);
        byte[] traceBytes = Files.readAllBytes(sourceTrace);
        List<JsonNode> questions = selectQuestions(questionBytes);
        SourceTrace source = validateSourceTrace(traceBytes, questions, model);
        Map<String, JsonNode> sourceRows = source.rows();
        Set<String> selectedKeys = parseKeys(System.getProperty("exp001.keys"));
        Set<Target> targets = parseTargets(System.getProperty("exp001.variants"), selectedKeys);
        List<JsonNode> selectedQuestions = questions.stream()
                .filter(question -> selectedKeys.contains(question.path("key").asString()))
                .toList();
        String archiveDataVersion = "AGENT_DATA_INDEX.json-SHA256-"
                + sha256(Files.readAllBytes(ARCHIVE_INDEX));

        var client = new BudgetedClient(
                env.getRequiredProperty("dashscope.api-key"),
                env.getRequiredProperty("dashscope.base-url"), model,
                timeoutMs, new Budget(maxModelRequests, maxInputBytes, maxInputTokens, maxOutputTokens));
        var agent = new AgentService(client, tools);
        var budget = client.budget;

        Path output = Path.of("target/exp001", run, "raw.jsonl");
        Files.createDirectories(output.toAbsolutePath().getParent());
        var header = new LinkedHashMap<String, Object>();
        header.put("format", "spire-exp001-1");
        header.put("runId", run);
        header.put("started", Instant.now().toString());
        header.put("model", model);
        header.put("temperature", 0.2);
        header.put("maxOutputTokensPerRequest", MAX_OUTPUT_TOKENS);
        header.put("questionSha256", sha256(questionBytes));
        header.put("sourceTraceSha256", sha256(traceBytes));
        header.put("sourceTraceRunId", source.header().path("runId").asString(""));
        header.put("databaseVersion", databaseVersion);
        header.put("policyVersion", policyVersion);
        header.put("archiveDataVersion", archiveDataVersion);
        header.put("selectedKeys", selectedQuestions.stream().map(q -> q.path("key").asString()).toList());
        header.put("targets", targets.stream().map(Target::label).toList());
        header.put("timeoutMs", effectiveTimeoutMs);
        if (timeoutMs != null) {
            var timeoutCondition = new LinkedHashMap<String, Object>();
            timeoutCondition.put("requestTimeoutMs", timeoutMs);
            timeoutCondition.put("baselineReadTimeoutMs", DEFAULT_TIMEOUT_MS);
            timeoutCondition.put("baselineConnectTimeoutMs", DEFAULT_CONNECT_TIMEOUT_MS);
            timeoutCondition.put("autoRetries", 0);
            timeoutCondition.put("note", "exp001.timeoutMs overrides the LangChain4j OpenAiChatModel timeout, which sets both read and connect timeout; the original run used defaults (60000 ms read / 15000 ms connect). SDK automatic retries remain disabled (maxRetries=0).");
            header.put("timeoutCondition", timeoutCondition);
        }
        header.put("strategyCorpusConfigured", env.containsProperty("spire.strategy.corpus"));
        header.put("strategyCacheConfigured", env.containsProperty("spire.strategy.cache"));
        header.put("budget", Map.of("maxModelRequests", maxModelRequests,
                "maxSerializedInputBytes", maxInputBytes,
                "maxOutputTokensPerRequest", MAX_OUTPUT_TOKENS,
                "maxInputTokens", maxInputTokens,
                "maxOutputTokens", maxOutputTokens));
        header.put("toolSpecs", tools.specifications().stream().map(Object::toString).toList());

        try (var writer = Files.newBufferedWriter(output, UTF_8, StandardOpenOption.CREATE_NEW)) {
            writer.write(JSON.writeValueAsString(header));
            writer.newLine();
            writer.flush();
            for (JsonNode question : selectedQuestions) {
                String key = question.path("key").asString();
                String text = question.path("turns").get(0).stringValue();
                JsonNode historical = sourceRows.get(key);
                if (targets.contains(new Target(key, "A")))
                    runAndWrite(writer, key, "A", "A", text, List.of(), client,
                            () -> directAnswer(client, text));
                if (targets.contains(new Target(key, "B_FULL")))
                    runAndWrite(writer, key, "B", "B_FULL", text, executedResults(historical, -1), client,
                            () -> directAnswer(client, directPrompt(text, executedResults(historical, -1))));
                if (isFirst2Key(key) && targets.contains(new Target(key, "B_FIRST2"))) {
                    var firstTwo = executedResults(historical, 2);
                    runAndWrite(writer, key, "B", "B_FIRST2", text, firstTwo, client,
                            () -> directAnswer(client, directPrompt(text, firstTwo)));
                }
                if (targets.contains(new Target(key, "C_MINIMAL")))
                    runAndWrite(writer, key, "C", "C_MINIMAL", text, List.of(), client,
                            () -> minimalAgent(client, text));
                if (targets.contains(new Target(key, "D_CURRENT")))
                    runAndWrite(writer, key, "D", "D_CURRENT", text, List.of(), client,
                            () -> currentAgent(agent, text));
            }
        }
    }

    private void runAndWrite(java.io.BufferedWriter writer, String key, String group, String variant,
                             String question, List<Map<String, Object>> evidence, BudgetedClient client,
                             java.util.concurrent.Callable<VariantResult> execution) throws Exception {
        var capture = new RequestCapture();
        client.begin(capture);
        long start = System.nanoTime();
        VariantResult result;
        IllegalStateException budgetFailure = null;
        try {
            result = execution.call();
        } catch (IllegalStateException error) {
            if (error.getMessage() != null && error.getMessage().startsWith("EXP-001")) {
                budgetFailure = error;
                result = new VariantResult();
                result.reason = "BUDGET_STOP";
                result.error = error.getClass().getName() + ": " + Objects.toString(error.getMessage(), "");
            } else {
                result = new VariantResult();
                result.reason = "ERROR";
                result.error = error.getClass().getName() + ": " + Objects.toString(error.getMessage(), "");
            }
        } catch (Exception error) {
            result = new VariantResult();
            result.reason = "ERROR";
            result.error = error.getClass().getName() + ": " + Objects.toString(error.getMessage(), "");
        } finally {
            client.end();
        }
        if (budgetFailure != null && capture.requests.isEmpty())
            throw budgetFailure;
        var row = new LinkedHashMap<String, Object>();
        row.put("key", key);
        row.put("group", group);
        row.put("variant", variant);
        row.put("question", question);
        row.put("answer", result.answer);
        row.put("terminationReason", result.reason);
        row.put("modelRequests", capture.requests.size());
        row.put("toolCalls", result.toolCalls);
        row.put("toolRequests", result.calls.size());
        row.put("tokenUsage", aggregateUsage(capture.requests));
        row.put("elapsedMs", (System.nanoTime() - start) / 1e6);
        row.put("timeoutMs", client.timeoutMs == null ? DEFAULT_TIMEOUT_MS : client.timeoutMs);
        row.put("evidence", evidence);
        row.put("requests", capture.requests);
        row.put("calls", result.calls);
        if (budgetFailure != null) row.put("partial", true);
        if (result.agentTrace != null) row.put("agentTrace", result.agentTrace);
        if (result.error != null) row.put("error", result.error);
        writer.write(JSON.writeValueAsString(row));
        writer.newLine();
        writer.flush();
        if (budgetFailure != null) throw budgetFailure;
    }

    private VariantResult directAnswer(BudgetedClient client, String prompt) {
        ChatResponse response = client.chat(ChatRequest.builder()
                .messages(UserMessage.from(prompt))
                .build());
        var result = new VariantResult();
        var message = response.aiMessage();
        result.answer = message.text();
        result.reason = message.hasToolExecutionRequests() ? "UNAVAILABLE_TOOL_REQUEST" : "ANSWER";
        if (message.hasToolExecutionRequests())         message.toolExecutionRequests().forEach(request -> result.calls.add(Map.of(
                "tool", request.name(), "arguments", request.arguments())));
        return result;
    }

    private VariantResult minimalAgent(BudgetedClient client, String question) {
        var result = new VariantResult();
        var messages = new ArrayList<ChatMessage>();
        messages.add(SystemMessage.from(MINIMAL_PROMPT));
        messages.add(UserMessage.from(question));
        var guard = new RepeatGuard();
        int toolRounds = 0;
        while (true) {
            ChatResponse response = client.chat(ChatRequest.builder()
                    .messages(messages)
                    .toolSpecifications(tools.specifications())
                    .maxOutputTokens(MAX_OUTPUT_TOKENS)
                    .build());
            AiMessage assistant = response.aiMessage();
            if (!assistant.hasToolExecutionRequests()) {
                result.answer = assistant.text();
                result.reason = "ANSWER";
                return result;
            }
            var roundCalls = new ArrayList<Map<String, Object>>();
            for (var toolRequest : assistant.toolExecutionRequests()) {
                var call = new LinkedHashMap<String, Object>();
                call.put("tool", toolRequest.name());
                call.put("arguments", toolRequest.arguments());
                call.put("status", "SKIPPED");
                call.put("result", null);
                roundCalls.add(call);
                result.calls.add(call);
            }
            if (toolRounds >= MAX_TOOL_ROUNDS) {
                result.reason = "ROUND_LIMIT";
                result.answer = "工具调用轮数达到上限，暂时无法完成回答。";
                return result;
            }
            RepeatGuard.Action action = guard.beforeRound(assistant.toolExecutionRequests());
            if (action == RepeatGuard.Action.STOP) {
                result.reason = "REPEAT_LIMIT";
                result.answer = "连续三轮请求同一项查询，已停止重复调用。请补充或调整查询条件。";
                return result;
            }
            messages.add(assistant);
            var requests = assistant.toolExecutionRequests().iterator();
            for (int i = 0; i < assistant.toolExecutionRequests().size(); i++) {
                var toolRequest = assistant.toolExecutionRequests().get(i);
                boolean reuse = action == RepeatGuard.Action.REUSE;
                var call = roundCalls.get(i);
                long toolStart = System.nanoTime();
                String toolResult;
                try {
                    if (reuse) {
                        toolResult = guard.reuse();
                    } else {
                        result.toolCalls++;
                        toolResult = tools.execute(toolRequest.name(), toolRequest.arguments());
                        guard.remember(toolResult);
                    }
                    call.put("status", reuse ? "REUSED" : "EXECUTED");
                    call.put("result", toolResult);
                } catch (RuntimeException error) {
                    call.put("status", "FAILED");
                    call.put("error", error.getClass().getName());
                    throw error;
                } finally {
                    call.put("elapsedMs", (System.nanoTime() - toolStart) / 1e6);
                }
                messages.add(ToolExecutionResultMessage.from(requests.next(), toolResult));
            }
            toolRounds++;
        }
    }

    private VariantResult currentAgent(AgentService agent, String question) {
        var result = new VariantResult();
        Logger logger = (Logger) LoggerFactory.getLogger(AgentService.class);
        Thread owner = Thread.currentThread();
        var listener = new AppenderBase<ILoggingEvent>() {
            String payload;
            @Override protected void append(ILoggingEvent event) {
                if (Thread.currentThread() == owner && "agent_trace {}".equals(event.getMessage()))
                    payload = event.getArgumentArray()[0].toString();
            }
        };
        listener.start();
        logger.addAppender(listener);
        try {
            AgentTrace trace = agent.chatWithTrace(question);
            result.answer = trace.answer;
            result.reason = trace.reason;
            result.toolCalls = trace.toolCalls;
            result.agentTrace = JSON.valueToTree(trace);
            copyCalls(result, result.agentTrace);
        } catch (RuntimeException error) {
            if (error instanceof IllegalStateException && error.getMessage() != null
                    && error.getMessage().startsWith("EXP-001"))
                throw error;
            result.reason = "ERROR";
            result.error = error.getClass().getName() + ": " + Objects.toString(error.getMessage(), "");
            if (listener.payload != null) {
                result.agentTrace = JSON.readTree(listener.payload);
                result.toolCalls = result.agentTrace.path("toolCalls").asInt(0);
                copyCalls(result, result.agentTrace);
            }
        } finally {
            logger.detachAppender(listener);
            listener.stop();
        }
        return result;
    }

    private static void copyCalls(VariantResult result, JsonNode trace) {
        JsonNode rounds = trace.path("rounds");
        for (JsonNode round : rounds) {
            for (JsonNode call : round.path("calls")) {
                var item = new LinkedHashMap<String, Object>();
                item.put("tool", call.path("name").asString());
                item.put("arguments", call.path("arguments").asString());
                item.put("status", call.path("status").asString());
                item.put("result", call.has("result") && !call.get("result").isNull()
                        ? call.path("result").stringValue() : null);
                result.calls.add(item);
            }
        }
    }

    private static Map<String, Object> aggregateUsage(List<Map<String, Object>> requests) {
        var result = new LinkedHashMap<String, Object>();
        for (String field : List.of("inputTokens", "outputTokens", "totalTokens")) {
            int total = 0;
            boolean known = true;
            for (var request : requests) {
                Object value = request.get(field);
                if (!(value instanceof Number number)) {
                    known = false;
                } else {
                    total += number.intValue();
                }
            }
            result.put(field, known ? total : null);
        }
        int reasoning = 0;
        boolean reasoningKnown = false;
        for (var request : requests) {
            if (request.get("reasoningTokens") instanceof Number number) {
                reasoning += number.intValue();
                reasoningKnown = true;
            }
        }
        result.put("reasoningTokens", reasoningKnown ? reasoning : null);
        return result;
    }

    private static Integer reasoningTokens(TokenUsage usage) {
        if (usage instanceof OpenAiTokenUsage openAiUsage && openAiUsage.outputTokensDetails() != null)
            return openAiUsage.outputTokensDetails().reasoningTokens();
        return null;
    }

    private static String directPrompt(String question, List<Map<String, Object>> evidence) {
        return question + "\n\n请依据下列数据回答；若数据不足以支持结论，请明确说明信息不足，不要假设未提供的事实。\n" +
                "已执行工具的真实返回数据（原样）：\n" +
                JSON.writeValueAsString(evidence);
    }

    private static List<Map<String, Object>> executedResults(JsonNode row, int roundLimit) {
        JsonNode traces = row.path("traces");
        if (!traces.isArray() || traces.size() != 1)
            throw new IllegalArgumentException("Expected one historical trace for " + row.path("key").asString());
        JsonNode rounds = traces.get(0).path("rounds");
        int count = roundLimit < 0 ? rounds.size() : Math.min(roundLimit, rounds.size());
        var results = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < count; i++) {
            for (JsonNode call : rounds.get(i).path("calls")) {
                if (!"EXECUTED".equals(call.path("status").asString()) || !call.path("result").isString())
                    continue;
                var record = new LinkedHashMap<String, Object>();
                record.put("round", i + 1);
                record.put("tool", call.path("name").asString());
                record.put("arguments", call.path("arguments").asString());
                record.put("result", call.path("result").stringValue());
                results.add(record);
            }
        }
        return List.copyOf(results);
    }

    private static List<JsonNode> selectQuestions(byte[] content) throws IOException {
        var rows = new LinkedHashMap<String, JsonNode>();
        for (JsonNode row : readJsonLines(content)) {
            String key = row.path("key").asString("");
            if (rows.putIfAbsent(key, row) != null)
                throw new IllegalArgumentException("Duplicate question " + key);
        }
        List<String> expected = List.of("D01", "D04", "D19", "D29", "D41", "D43");
        if (rows.size() != 50 || !rows.keySet().containsAll(expected))
            throw new IllegalArgumentException("Expected the unchanged dev-v1 question snapshot");
        return expected.stream().map(rows::get).toList();
    }

    private static SourceTrace validateSourceTrace(byte[] content, List<JsonNode> questions,
                                                    String model) throws Exception {
        List<JsonNode> records = readJsonLines(content);
        if (records.isEmpty()) throw new IllegalArgumentException("Empty historical trace");
        JsonNode header = records.getFirst();
        String questionHash = sha256(Files.readAllBytes(QUESTIONS));
        if (!"spire-dev-1".equals(header.path("format").asString())
                || !questionHash.equals(header.path("questionsSha").asString())
                || header.path("config").path("offline").asBoolean(true)
                || !model.equals(header.path("config").path("model").asString()))
            throw new IllegalArgumentException("Historical trace must be live and match this question/model snapshot");
        var rows = new HashMap<String, JsonNode>();
        for (JsonNode row : records.subList(1, records.size())) {
            if (rows.putIfAbsent(row.path("key").asString(), row) != null)
                throw new IllegalArgumentException("Duplicate historical trace question");
        }
        for (JsonNode question : questions) {
            String key = question.path("key").asString();
            JsonNode row = rows.get(key);
            if (row == null || !question.path("turns").get(0).stringValue()
                    .equals(row.path("traces").get(0).path("question").asString()))
                throw new IllegalArgumentException("Historical trace question mismatch: " + key);
        }
        return new SourceTrace(header, rows);
    }

    static List<JsonNode> readJsonLines(byte[] content) throws IOException {
        var records = new ArrayList<JsonNode>();
        int lineNumber = 0;
        for (String line : new String(content, UTF_8).lines().toList()) {
            lineNumber++;
            if (line.isBlank())
                throw new IllegalArgumentException("Blank JSONL record at line " + lineNumber);
            records.add(JSON.readTree(line));
        }
        return List.copyOf(records);
    }

    private static String required(String property) {
        String value = System.getProperty(property, "").trim();
        if (value.isEmpty()) throw new IllegalArgumentException("Set -" + property);
        return value;
    }

    private static long longProperty(String property, long defaultValue) {
        Long value = optionalLongProperty(property);
        return value == null ? defaultValue : value;
    }

    private static Long optionalLongProperty(String property) {
        String value = System.getProperty(property, "").trim();
        if (value.isEmpty()) return null;
        try {
            long parsed = Long.parseLong(value);
            if (parsed <= 0) throw new IllegalArgumentException("-" + property + " must be positive");
            return parsed;
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("-" + property + " must be an integer: " + value);
        }
    }

    private static Set<String> parseKeys(String property) {
        if (property == null || property.isBlank()) return new LinkedHashSet<>(ALL_KEYS);
        Set<String> keys = new LinkedHashSet<>();
        for (String raw : property.split(",")) {
            String key = raw.trim();
            if (!ALL_KEYS.contains(key))
                throw new IllegalArgumentException("Unknown EXP-001 key: " + raw);
            if (!keys.add(key))
                throw new IllegalArgumentException("Duplicate EXP-001 key: " + key);
        }
        if (keys.isEmpty()) throw new IllegalArgumentException("No EXP-001 keys selected");
        return keys;
    }

    private static Set<Target> parseTargets(String property, Set<String> keys) {
        Set<Target> targets = new LinkedHashSet<>();
        if (property == null || property.isBlank()) {
            for (String key : keys) {
                for (String variant : ALL_VARIANTS) {
                    if ("B_FIRST2".equals(variant) && !isFirst2Key(key)) continue;
                    targets.add(new Target(key, variant));
                }
            }
            return targets;
        }
        for (String raw : property.split(",")) {
            String token = raw.trim();
            if (token.isEmpty())
                throw new IllegalArgumentException("Empty EXP-001 variant entry");
            if (token.contains(":")) {
                String[] parts = token.split(":", 2);
                String key = parts[0].trim();
                String variant = parts[1].trim();
                if (!ALL_KEYS.contains(key) || !keys.contains(key))
                    throw new IllegalArgumentException("Variant target key not selected: " + token);
                if (!ALL_VARIANTS.contains(variant))
                    throw new IllegalArgumentException("Unknown EXP-001 variant: " + token);
                if ("B_FIRST2".equals(variant) && !isFirst2Key(key))
                    throw new IllegalArgumentException("B_FIRST2 is only defined for D01 and D29");
                if (!targets.add(new Target(key, variant)))
                    throw new IllegalArgumentException("Duplicate EXP-001 target: " + token);
            } else {
                if (!ALL_VARIANTS.contains(token))
                    throw new IllegalArgumentException("Unknown EXP-001 variant: " + token);
                for (String key : keys) {
                    if ("B_FIRST2".equals(token) && !isFirst2Key(key)) continue;
                    if (!targets.add(new Target(key, token)))
                        throw new IllegalArgumentException("Duplicate EXP-001 target: " + key + "/" + token);
                }
            }
        }
        if (targets.isEmpty()) throw new IllegalArgumentException("No EXP-001 targets selected");
        return targets;
    }

    private static boolean isFirst2Key(String key) {
        return key.equals("D01") || key.equals("D29");
    }

    private static String sha256(byte[] input) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
    }

    private static final class VariantResult {
        String answer;
        String reason;
        String error;
        int toolCalls;
        JsonNode agentTrace;
        final List<Object> calls = new ArrayList<>();
    }

    private static final class RequestCapture {
        final List<Map<String, Object>> requests = new ArrayList<>();
    }

    private record SourceTrace(JsonNode header, Map<String, JsonNode> rows) {}

    private record Target(String key, String variant) {
        String label() {
            return key + "/" + variant;
        }
    }

    private static final class Budget {
        final long maxRequests;
        final long maxInputBytes;
        final long maxInputTokens;
        final long maxOutputTokens;
        long requests;
        long inputBytes;
        long inputTokens;
        long outputTokens;
        long reasoningTokens;

        Budget(long maxRequests, long maxInputBytes, long maxInputTokens, long maxOutputTokens) {
            this.maxRequests = maxRequests;
            this.maxInputBytes = maxInputBytes;
            this.maxInputTokens = maxInputTokens;
            this.maxOutputTokens = maxOutputTokens;
        }

        void reserve(long bytes) {
            if (requests >= maxRequests)
                throw new IllegalStateException("EXP-001 model-request budget exhausted: used="
                        + requests + " cap=" + maxRequests);
            if (bytes > 80_000 || inputBytes + bytes > maxInputBytes)
                throw new IllegalStateException("EXP-001 serialized-input budget exhausted: used="
                        + inputBytes + " next=" + bytes + " cap=" + maxInputBytes);
            if (inputTokens >= maxInputTokens)
                throw new IllegalStateException("EXP-001 input-token budget exhausted: used="
                        + inputTokens + " cap=" + maxInputTokens);
            if (outputTokens >= maxOutputTokens)
                throw new IllegalStateException("EXP-001 output-token budget exhausted: used="
                        + outputTokens + " cap=" + maxOutputTokens);
            requests++;
            inputBytes += bytes;
        }

        void recordUsage(Integer input, Integer output, Integer reasoning) {
            if (input != null) inputTokens += input;
            if (output != null) outputTokens += output;
            if (reasoning != null) reasoningTokens += reasoning;
        }
    }

    private static final class BudgetedClient extends LangChainClient {
        final Budget budget;
        final Long timeoutMs;
        private final String model;
        private final ChatModel timeoutModel;
        private RequestCapture active;

        BudgetedClient(String apiKey, String baseUrl, String model, Long timeoutMs, Budget budget) {
            super(apiKey, baseUrl, model, 0);
            this.model = model;
            this.timeoutMs = timeoutMs;
            this.budget = budget;
            this.timeoutModel = timeoutMs == null ? null : OpenAiChatModel.builder()
                    .baseUrl(baseUrl)
                    .apiKey(apiKey)
                    .modelName(model)
                    .temperature(0.2)
                    .maxRetries(0)
                    .timeout(Duration.ofMillis(timeoutMs))
                    .build();
        }

        void begin(RequestCapture capture) {
            if (active != null) throw new IllegalStateException("Concurrent EXP-001 case execution");
            active = capture;
        }

        void end() {
            active = null;
        }

        @Override public ChatResponse chat(ChatRequest request) {
            if (active == null) throw new IllegalStateException("No active EXP-001 case");
            ChatRequest limited = request.toBuilder().maxOutputTokens(MAX_OUTPUT_TOKENS).build();
            String messages = limited.messages().toString();
            String specs = limited.toolSpecifications() == null ? "[]" : limited.toolSpecifications().toString();
            long bytes = (messages + specs).getBytes(StandardCharsets.UTF_8).length;
            budget.reserve(bytes);
            var record = new LinkedHashMap<String, Object>();
            record.put("promptMessages", limited.messages().stream().map(Object::toString).toList());
            record.put("toolSpecifications", specs);
            record.put("model", model);
            record.put("temperature", 0.2);
            record.put("maxOutputTokens", MAX_OUTPUT_TOKENS);
            record.put("timeoutMs", timeoutMs == null ? DEFAULT_TIMEOUT_MS : timeoutMs);
            record.put("serializedInputBytes", bytes);
            long start = System.nanoTime();
            try {
                ChatResponse response = timeoutModel == null ? super.chat(limited) : timeoutModel.chat(limited);
                record.put("elapsedMs", (System.nanoTime() - start) / 1e6);
                var usage = response.tokenUsage();
                Integer inputTokens = usage == null ? null : usage.inputTokenCount();
                Integer outputTokens = usage == null ? null : usage.outputTokenCount();
                Integer reasoningTokens = reasoningTokens(usage);
                record.put("inputTokens", inputTokens);
                record.put("outputTokens", outputTokens);
                record.put("totalTokens", usage == null ? null : usage.totalTokenCount());
                record.put("reasoningTokens", reasoningTokens);
                record.put("finishReason", Objects.toString(response.finishReason(), null));
                budget.recordUsage(inputTokens, outputTokens, reasoningTokens);
                active.requests.add(record);
                return response;
            } catch (RuntimeException error) {
                record.put("elapsedMs", (System.nanoTime() - start) / 1e6);
                record.put("error", error.getClass().getName());
                record.put("inputTokens", null);
                record.put("outputTokens", null);
                record.put("totalTokens", null);
                record.put("reasoningTokens", null);
                active.requests.add(record);
                throw error;
            }
        }

    }
}
