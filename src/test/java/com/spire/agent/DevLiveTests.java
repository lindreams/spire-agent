package com.spire.agent;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.spire.agent.client.LangChainClient;
import com.spire.agent.service.AgentService;
import com.spire.agent.service.AgentTrace;
import com.spire.agent.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;

import java.nio.file.Path;
import java.util.Map;

@SpringBootTest
@EnabledIfSystemProperty(named = "dev.live", matches = "true")
class DevLiveTests {
    @Autowired AgentService agent;
    @Autowired LangChainClient client;
    @Autowired ToolRegistry tools;
    @Autowired Environment env;

    @Test void collect() throws Exception {
        String run = System.getProperty("dev.run", "");
        String revision = System.getProperty("dev.revision", "");
        if (!run.matches("[a-zA-Z0-9_-]{1,80}") || run.equalsIgnoreCase("offline-example") || revision.isBlank())
            throw new IllegalArgumentException("Set dev.run and dev.revision");
        var config = Map.<String, Object>of("label", run, "revision", revision, "offline", false,
                "model", env.getRequiredProperty("dashscope.model"),
                "tools", tools.specifications().stream().map(s -> s.name()).toList(),
                "strategyEnabled", env.containsProperty("spire.strategy.corpus"),
                "profile", System.getProperty("dev.profile", "default"));
        DevRun.run(Path.of("target/dev-eval", run, "raw.jsonl"), System.getProperty("dev.keys", ""),
                config, tools, registry -> {
                    var service = registry.hasFixture() ? new AgentService(client, registry) : agent;
                    return question -> capture(service, question);
                });
    }

    // AgentService rethrows failures after logging its partial trace in finally.
    static AgentTrace capture(AgentService service, String question) {
        var logger = (Logger) LoggerFactory.getLogger(AgentService.class);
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
            return service.chatWithTrace(question);
        } catch (RuntimeException ex) {
            if (listener.payload != null) {
                var trace = DevRun.JSON.readTree(listener.payload);
                if (question.equals(trace.path("question").asString("")))
                    throw new DevRun.TraceFailure(ex, trace);
            }
            throw ex;
        } finally {
            logger.detachAppender(listener);
            listener.stop();
        }
    }
}
