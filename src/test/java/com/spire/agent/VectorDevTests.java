package com.spire.agent;

import com.spire.agent.retrieval.*;
import com.spire.agent.retrieval.VectorSearch.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class VectorDevTests {
    private final VectorSearch search = new VectorSearch();
    private final ObjectMapper json = new ObjectMapper();

    @Test void boundaries() {
        float[] q = {1,0};
        var docs = List.of(new VectorDocument("b","",new float[]{0,1}),
                new VectorDocument("a","",q), new VectorDocument("c","",new float[]{-1,0}));
        for (int k : new int[]{0,1,2,3,4}) {
            assertEquals(List.of("a","b","c").subList(0,Math.min(k,3)),
                    search.search(q,docs,k).stream().map(SearchResult::id).toList());
        }
        assertTrue(search.search(q,List.of(),3).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> search.search(q,docs,-1));
    }

    private float[] vector(Path dir, String text, EmbeddingClient client) throws Exception {
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(UTF_8)));
        Path file = dir.resolve(hash + ".json");
        if (!Files.exists(file)) {
            float[] v = client.embed(text);
            assertEquals(1024, v.length);
            Path tmp = Files.createTempFile(dir,"vec",".tmp");
            Files.writeString(tmp,json.writeValueAsString(v));
            Files.move(tmp,file);
        }
        float[] v = json.readValue(Files.readString(file),float[].class);
        assertEquals(1024,v.length);
        return v;
    }

    @Test
    @EnabledIfSystemProperty(named="vector.live", matches="true")
    void development() throws Exception {
        Path data = Path.of(System.getProperty("vector.data","D:/JavaBackendLearning/knowledge-lab-dec18/v1"));
        Path cache = Files.createDirectories(Path.of("target/vector-cache/text-embedding-v4-1024"));
        var client = new EmbeddingClient(Objects.requireNonNull(System.getenv("DASHSCOPE_API_KEY")),
                Objects.requireNonNull(System.getenv("DASHSCOPE_BASE_URL")));
        var docs = new ArrayList<VectorDocument>();
        for (String line : Files.readAllLines(data.resolve("corpus.jsonl"))) {
            var row = json.readTree(line);
            String text = row.get("text").asString();
            docs.add(new VectorDocument(row.get("id").asString(),text,vector(cache,text,client)));
        }
        assertEquals(50,docs.size());
        docs.sort(Comparator.comparing(VectorDocument::id));
        var baseline = json.readTree(Files.readString(data.resolve("dev-results.json")));
        Map<String,String> ranks = new HashMap<>();
        for (var row : baseline.get("results"))
            ranks.put(row.get("id").asString(),row.get("rank").toString());
        List<Object> results = new ArrayList<>();
        int hit1=0, hit3=0;
        double rr=0;
        for (String line : Files.readAllLines(data.resolve("dev.jsonl"))) {
            var test = json.readTree(line);
            var request = test.get("request");
            assertFalse(request.has("gameCode"), "Add version filtering before evaluating new cases");
            String id = test.get("id").asString();
            float[] q = vector(cache,request.get("question").asString(),client);
            var ids = search.search(q,docs,docs.size()).stream().map(SearchResult::id).toList();
            assertEquals(docs.size(), ids.size());
            Set<String> gold = new HashSet<>();
            for (var g : test.get("relevantIds")) gold.add(g.asString());
            int rank = 1;
            while (rank <= ids.size() && !gold.contains(ids.get(rank-1))) rank++;
            assertTrue(rank <= ids.size(), id);
            if (rank==1) hit1++;
            if (rank<=3) hit3++;
            rr += 1.0/rank;
            results.add(Map.of("id",id,"rank",rank,"top3",ids.subList(0,3)));
            System.out.printf("%s BM25=%s vector=%d top3=%s%n",id,ranks.get(id),rank,ids.subList(0,3));
        }
        assertEquals(15,results.size());
        double mrr = rr/results.size();
        System.out.printf("Hit@1=%d/15 Hit@3=%d/15 MRR=%.4f%n",hit1,hit3,mrr);
        Files.writeString(Path.of("target/vector-dev.json"), json.writeValueAsString(
                Map.of("count",results.size(),"hit1",hit1,"hit3",hit3,"mrr",mrr,"results",results)));
    }
}
