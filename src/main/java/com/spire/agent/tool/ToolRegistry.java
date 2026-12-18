package com.spire.agent.tool;

import dev.langchain4j.agent.tool.ToolSpecification;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
public class ToolRegistry {

    private final Map<String, AgentTool> toolMap;

    private final List<ToolSpecification> specifications;

    public ToolRegistry(List<AgentTool> tools) {

        Map<String, AgentTool> map = new HashMap<>();

        List<ToolSpecification> specs = new ArrayList<>();

        for (AgentTool tool : tools) {

            ToolSpecification specification = tool.specification();
            // 1. 获取当前工具的 specification
            String toolName = specification.name();
            // 2. 获取工具名称
            if (map.putIfAbsent(toolName, tool) != null) {
                throw new IllegalStateException(
                        "工具名称重复：" + toolName
                );
            }
            // 3. 将名称和工具实例加入 map
            specs.add(specification);
            // 4. 将工具描述加入 specs

        }

        this.toolMap = Map.copyOf(map);
        this.specifications = List.copyOf(specs);
    }

    public List<ToolSpecification> specifications() {
        return specifications;
    }

    public String execute(String name, String arguments) {
        AgentTool tool = toolMap.get(name);
        // 1. 根据 name 从 toolMap 获取工具实例
        if (tool == null) {
            return """
            {
                "error": "UNKNOWN_TOOL",
                "message": "请求的工具不存在，请从已提供的工具列表中重新选择"
            }
            """;
        }
        // 2. 如果工具不存在，返回结构化错误
        // {"error":"UNKNOWN_TOOL"}
        return tool.execute(arguments);
        // 3. 调用工具实例的 execute 方法并返回结果
    }
}