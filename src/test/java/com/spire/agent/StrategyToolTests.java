package com.spire.agent;

import com.spire.agent.retrieval.EmbeddingClient;
import com.spire.agent.tool.*;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class StrategyToolTests {
    @Test
    @EnabledIfSystemProperty(named="strategy.check",matches="true")
    void cachedRetrieval() throws Exception {
        var json = new ObjectMapper();
        String cache = System.getProperty("strategy.cache","target/vector-cache/text-embedding-v4-1024");
        String corpus = System.getProperty("strategy.corpus","D:/JavaBackendLearning/knowledge-lab-dec18/v1/corpus.jsonl");
        var fake = new EmbeddingClient("unused","http://127.0.0.1:1/v1") {
            public float[] embed(String text) {
                assertEquals("休息还是升级",text);
                float[] v = new float[1024];
                v[0]=1;
                return v;
            }
        };
        var registry = new ToolRegistry(List.of(new StrategyTool(fake,json,corpus,cache)));
        String args = """
                {"gameCode":"STS1","character":"IRONCLAD","question":"休息还是升级"}
                """;
        var hits = json.readTree(registry.execute("search_strategy",args));
        assertTrue(hits.isArray());
        assertEquals(3,hits.size());
        for (var hit : hits) {
            assertTrue(hit.has("id") && hit.has("text") && hit.has("source"));
            assertFalse(hit.has("vector"));
        }
        assertTrue(registry.execute("search_strategy",args.replace("STS1","STS2")).contains("ONLY_STS1"));
        assertTrue(registry.execute("search_strategy","{}").contains("INVALID_ARGUMENT"));
    }
}
