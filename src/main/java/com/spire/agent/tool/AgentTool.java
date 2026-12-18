package com.spire.agent.tool;

import dev.langchain4j.agent.tool.ToolSpecification;

public interface AgentTool {

    ToolSpecification specification();

    String execute(String arguments);

}