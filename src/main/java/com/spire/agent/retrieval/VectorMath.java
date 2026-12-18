package com.spire.agent.retrieval;

public final class VectorMath {

    private VectorMath() {
    }

    public static double cosineSimilarity(float[] a, float[] b) {

        if (a == null || b == null ||
                a.length != b.length || a.length == 0) {
            throw new IllegalArgumentException("向量参数不合法");
        }

        double dotProduct = 0;
        double normA = 0;
        double normB = 0;

        for(int i = 0; i < a.length; i++) {
            dotProduct += a[i] * b[i];
            normA += (double) a[i] * a[i];
            normB += (double) b[i] * b[i];
        }

        if (normA == 0 || normB == 0) {
            throw new IllegalArgumentException("零向量无法计算余弦相似度");
        }

        return dotProduct / (Math.sqrt(normA) * Math.sqrt(normB));
    }
}