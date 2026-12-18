package com.spire.agent;

import com.spire.agent.retrieval.EmbeddingClient;
import com.spire.agent.retrieval.VectorMath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class EmbeddingClientTests {
    @Test
    void rejectsInvalidInput() {
        var client = new EmbeddingClient("unused", "http://127.0.0.1:1/v1");
        for (String text : new String[]{null, "", " \t\n"}) {
            assertThrows(IllegalArgumentException.class, () -> client.embed(text));
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "embedding.live", matches = "true")
    void testSimilarity() {
        var client = new EmbeddingClient(required("DASHSCOPE_API_KEY"), required("DASHSCOPE_BASE_URL"));
        float[] query = client.embed("火堆该睡觉还是升级？");
        float[] related = client.embed("在篝火根据生命值选择休息或锻造");
        float[] unrelated = client.embed("黄金偶像能够增加金币收益");

        assertTrue(query.length > 0);
        assertEquals(query.length, related.length);
        assertEquals(query.length, unrelated.length);
        System.out.println("维度 = " + query.length);
        System.out.println("问题向量前10项 = " + Arrays.toString(Arrays.copyOf(query, Math.min(10, query.length))));
        double a = VectorMath.cosineSimilarity(query, related);
        double b = VectorMath.cosineSimilarity(query, unrelated);
        System.out.printf("篝火策略 = %.6f%n金币收益 = %.6f%n", a, b);
        assertTrue(Double.isFinite(a) && Double.isFinite(b));
        assertTrue(a > b, "篝火策略应当比金币收益更相关");
    }

    private static String required(String name) {
        String value = System.getenv(name);
        assertTrue(value != null && !value.isBlank(), "缺少环境变量 " + name);
        return value;
    }
}
