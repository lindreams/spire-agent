package com.spire.agent.service;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/** 每次 chat 都新建一个。只检测连续的单工具只读轮次。 */
final class RepeatGuard {
    enum Action { EXECUTE, REUSE, STOP }

    private static final ObjectMapper JSON = new ObjectMapper();

    // 调用 ID 只用于协议配对。同一个 JSON 对象的字段顺序不影响 JsonNode.equals。
    private record Key(String tool, JsonNode arguments) {}

    private Key previous;
    private int streak;
    private String lastResult;

    Action beforeRound(List<ToolExecutionRequest> calls) {
        if (calls.size() != 1) {
            reset();
            return Action.EXECUTE;
        }
        var call = calls.get(0);
        if (!("get_card".equals(call.name()) || "search_cards".equals(call.name()))
                || call.arguments() == null) {
            reset();
            return Action.EXECUTE;
        }
        try {
            var arguments = JSON.readTree(call.arguments());
            if (arguments != null && arguments.isObject()) {
                return observe(new Key(call.name(), arguments));
            }
        } catch (JacksonException ignored) {
            // 无效输入交回原工具处理。
        }
        reset();
        return Action.EXECUTE;
    }

    private Action observe(Key current) {
        if (!current.equals(previous)) {
            previous = current;
            streak = 1;
            lastResult = null;
            return Action.EXECUTE;
        }

        streak++;

        if (streak == 2) return Action.REUSE;

        return Action.STOP;
    }

    void remember(String result) {
        if (previous == null) return;
        if (result != null) {
            try {
                var value = JSON.readTree(result);
                if (value != null && (value.isArray()
                        || (value.isObject() && !value.has("error") && value.path("found").isBoolean()))) {
                    lastResult = result;
                    return;
                }
            } catch (JacksonException ignored) {
                // 解析失败的工具结果不缓存。
            }
        }
        reset();
    }

    String reuse() {
        if (lastResult == null) throw new IllegalStateException("No previous tool result");
        return lastResult;
    }

    private void reset() {
        previous = null;
        streak = 0;
        lastResult = null;
    }
}
