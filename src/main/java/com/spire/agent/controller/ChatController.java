package com.spire.agent.controller;

import com.spire.agent.client.DashScopeClient;
import com.spire.agent.client.LangChainClient;
import com.spire.agent.service.AgentService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api")
public class ChatController {

    private final DashScopeClient dashScopeClient;
    private final LangChainClient langChainClient;
    private final AgentService agentService;

    public ChatController(DashScopeClient dashScopeClient, LangChainClient langChainClient, AgentService agentService) {
        this.dashScopeClient = dashScopeClient;
        this.langChainClient = langChainClient;
        this.agentService = agentService;
    }

    @GetMapping("/chat")
    public Map<String, String> chat(@RequestParam String message)
            throws Exception {

        String reply = dashScopeClient.chat(message);

        return Map.of(
                "question", message,
                "answer", reply
        );
    }

    @GetMapping("/chat/langchain")
    public Map<String, String> chatwithLangChain(@RequestParam String message) {
        String reply = agentService.chat(message);

        return Map.of(
                "question", message,
                "answer", reply
        );
    }
}