package com.spire.agent.retrieval;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class VectorSearch {
    public record VectorDocument(
            String id,
            String text,
            float[] vector
    ) {}
    public record SearchResult(
            String id,
            String text,
            double score
    ) {}

    public List<SearchResult> search(
            float[] queryVector,
            List<VectorDocument> documents,
            int topK
    ) {
        if (topK < 0) throw new IllegalArgumentException("negative topK");
        List<SearchResult> searchResults = new ArrayList<>();
        for(VectorDocument doc : documents) {
            double score = VectorMath.cosineSimilarity(
                    queryVector, doc.vector()
            );

            SearchResult result = new SearchResult(
                    doc.id(),
                    doc.text(),
                    score
            );

            searchResults.add(result);
        }

        searchResults.sort(
                Comparator.comparingDouble(SearchResult::score).reversed()
        );

        return searchResults.subList(0, Math.min(topK, searchResults.size()));
    }
}
