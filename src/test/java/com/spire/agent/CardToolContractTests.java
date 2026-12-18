package com.spire.agent;

import com.spire.agent.model.CardInfo;
import com.spire.agent.repository.CardRepository;
import com.spire.agent.service.CardService;
import com.spire.agent.tool.CardSearchTool;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CardToolContractTests {
    private final CardRepository repo = mock(CardRepository.class);
    private final CardService service = new CardService(repo);
    private final ObjectMapper json = new ObjectMapper();
    private final CardSearchTool tool = new CardSearchTool(service, json);

    private static CardInfo card(String id, String name, String color) {
        return new CardInfo("STS1", id, name, "Attack", "Basic", color,
                1, null, null, null, null);
    }

    private JsonNode search(String game, String locale, String name) {
        return json.readTree(tool.execute(json.writeValueAsString(Map.of(
                "gameCode", game, "locale", locale, "keyword", name))));
    }

    @Test
    void fallbackStaysInTheSameGameAndPreservesCandidateFields() {
        when(repo.searchByName("STS1", "en", "BASH"))
                .thenReturn(List.of(card("BASH", "Bash", "ironclad")));
        var row = search(" sts1 ", "zh", " BASH ").get(0);
        assertThat(row.get("matchedLocale").stringValue()).isEqualTo("en");
        assertThat(row.get("exactName").booleanValue()).isTrue();
        assertThat(row.get("externalId").stringValue()).isEqualTo("BASH");
        assertThat(row.get("damage").isNull()).isTrue();
        var order = inOrder(repo);
        order.verify(repo).searchByName("STS1", "zh", "BASH");
        order.verify(repo).searchByName("STS1", "en", "BASH");
        verifyNoMoreInteractions(repo);
    }

    @Test
    void chineseNameCanAlsoFallBackAndServiceStillHonorsExplicitLanguage() {
        when(repo.searchByName("STS1", "zh", "冲刺")).thenReturn(List.of(card("DASH", "冲刺", "silent")));
        assertThat(service.searchByName("STS1", "en", "冲刺")).isEmpty();
        var row = search("STS1", "en", "冲刺").get(0);
        assertThat(row.get("matchedLocale").stringValue()).isEqualTo("zh");
        assertThat(row.get("externalId").stringValue()).isEqualTo("DASH");
    }

    @Test
    void preferredLocaleHitAvoidsSecondQueryAndKeepsAmbiguityVisible() {
        when(repo.searchByName("STS1", "en", "Strike")).thenReturn(List.of(
                card("STRIKE_R", "Strike", "ironclad"), card("STRIKE_G", "Strike", "silent"),
                card("POMMEL_STRIKE", "Pommel Strike", "ironclad")));
        var rows = search("STS1", "en", "Strike");
        assertThat(rows.size()).isEqualTo(3);
        assertThat(rows.get(0).get("exactName").booleanValue()).isTrue();
        assertThat(rows.get(1).get("exactName").booleanValue()).isTrue();
        assertThat(rows.get(2).get("exactName").booleanValue()).isFalse();
        verify(repo, only()).searchByName("STS1", "en", "Strike");
    }

    @Test
    void twoMissesProduceAnEmptyArray() {
        assertThat(search("STS2", "zh", "UNKNOWN").toString()).isEqualTo("[]");
        verify(repo).searchByName("STS2", "zh", "UNKNOWN");
        verify(repo).searchByName("STS2", "en", "UNKNOWN");
        verifyNoMoreInteractions(repo);
    }

    @Test
    void invalidArgumentsDoNotLookLikeEmptyResults() {
        for (var args : List.of("{", "[]", "{}", "{\"gameCode\":1}",
                "{\"gameCode\":\"STS1\",\"keyword\":\"Dash\",\"locale\":\"fr\"}")) {
            var error = json.readTree(tool.execute(args));
            assertThat(error.get("error").stringValue()).isEqualTo("INVALID_ARGUMENT");
        }
        verifyNoInteractions(repo);
    }

    @Test
    void databaseFailureIsNotReportedAsAMiss() {
        when(repo.searchByName("STS1", "en", "Dash")).thenThrow(new IllegalStateException("DB"));
        assertThatThrownBy(() -> search("STS1", "en", "Dash")).isInstanceOf(IllegalStateException.class);
        verify(repo, only()).searchByName("STS1", "en", "Dash");
    }
}
