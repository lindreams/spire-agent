package com.spire.agent.controller;

import com.spire.agent.client.DashScopeClient;
import com.spire.agent.client.LangChainClient;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api")
public class ChatController {

    private final DashScopeClient dashScopeClient;
    private final LangChainClient langChainClient;

    public ChatController(DashScopeClient dashScopeClient, LangChainClient langChainClient) {
        this.dashScopeClient = dashScopeClient;
        this.langChainClient = langChainClient;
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
        String reply = langChainClient.chat(message);

        return Map.of(
                "question", message,
                "answer", reply
        );
    }
}