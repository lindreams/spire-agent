package com.spire.agent.tool;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Offline check that the real ArchiveTools bean reads the configured local archive. */
class ArchiveToolsOfflineTests {

    @Test
    void relicsToolReadsRealAnchorFromSpireDataDir() throws Exception {
        String directory = System.getenv("SPIRE_DATA_DIR");
        assertNotNull(directory, "Set SPIRE_DATA_DIR to the local archive data directory");
        assertFalse(directory.isBlank(), "SPIRE_DATA_DIR must not be blank");

        var mapper = new ObjectMapper();
        var tools = new ArchiveTools(mapper, directory);
        AgentTool relics = tools.relics();

        String result = relics.execute(
                "{\"gameCode\":\"STS1\",\"locale\":\"zh\",\"keyword\":\"Anchor\"}");

        assertFalse(result.contains("ARCHIVE_UNAVAILABLE"),
                "ArchiveTools must read real local archive data, got: " + result);
        JsonNode rows = mapper.readTree(result);
        assertTrue(rows.isArray(), "Expected array result: " + result);
        assertTrue(rows.size() > 0, "Expected at least one hit for Anchor: " + result);

        JsonNode first = rows.get(0);
        assertEquals("ANCHOR", first.path("source").path("id").asString());
        assertEquals("Anchor", first.path("source").path("name").asString());
        assertEquals("锚", first.path("zh").path("name").asString());
        assertEquals("每场战斗开始时获得 10 点 格挡 。", first.path("zh").path("description").asString());
        assertTrue(first.path("source").path("description").asString()
                .contains("Start each combat with 10 Block"));
        assertTrue(first.path("exactName").booleanValue());
    }
}
