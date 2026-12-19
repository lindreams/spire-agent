package com.spire.agent.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import tools.jackson.databind.JsonNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Exp001JsonlTests {
    @Test
    void parsesMultipleJsonObjectsAsSeparateJsonlRecords() throws Exception {
        byte[] content = """
                {"runId":"exp001-source"}
                {"key":"D01","status":"ANSWER"}
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8);

        List<JsonNode> records = Exp001LiveTests.readJsonLines(content);

        assertEquals(2, records.size());
        assertEquals("exp001-source", records.get(0).path("runId").asString());
        assertEquals("D01", records.get(1).path("key").asString());
    }

    @Test
    void parsesTheRealHistoricalTraceOffline() throws Exception {
        Path trace = Path.of(System.getProperty("exp001.trace",
                "target\\dev-eval\\baseline-20261219090204\\raw.jsonl"));
        Assumptions.assumeTrue(Files.isRegularFile(trace),
                "Real historical EXP-001 source trace is not available");

        List<JsonNode> records = Exp001LiveTests.readJsonLines(Files.readAllBytes(trace));

        assertTrue(records.size() > 2);
        assertEquals("spire-dev-1", records.getFirst().path("format").asString());
        assertEquals("1958d1a3-621a-42d1-bd0f-071ee5af663a",
                records.getFirst().path("runId").asString());
        assertTrue(records.stream().anyMatch(row -> "D01".equals(row.path("key").asString())));
        assertTrue(records.stream().anyMatch(row -> "D29".equals(row.path("key").asString())));
    }
}
