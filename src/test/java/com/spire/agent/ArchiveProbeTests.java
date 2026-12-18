package com.spire.agent;

import com.spire.agent.model.CardInfo;
import com.spire.agent.repository.CardRepository;
import com.spire.agent.service.CardService;
import com.spire.agent.tool.CardSearchTool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** Offline fixture for the tool layer. No database or model required.
 *  mvn "-Dspire.archive=D:/Projects/spire-archive" "-Dtest=ArchiveProbeTests" test
 *  Use "-Dspire.baseline=true" only when measuring the old single-language implementation.
 */
@EnabledIfSystemProperty(named = "spire.archive", matches = ".+")
class ArchiveProbeTests {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void mismatchedLanguageMatrix() throws Exception {
        boolean baseline = Boolean.getBoolean("spire.baseline");
        for (String game : List.of("STS1", "STS2")) {
            var tool = withLocalNames(game);
            for (String name : List.of("BASH", "Bash", "Dash", "Strike", "痛击", "冲刺", "NO_SUCH_CARD_XYZ_999")) {
                String locale = name.equals("痛击") || name.equals("冲刺") ? "en" : "zh";
                String args = json.writeValueAsString(Map.of("gameCode", game, "locale", locale, "keyword", name));
                JsonNode rows = json.readTree(tool.execute(args));
                assertThat(rows.isArray()).isTrue();
                int exact = 0;
                for (var row : rows) {
                    assertThat(row.get("gameCode").stringValue()).isEqualTo(game);
                    boolean match = row.get("name").stringValue().equalsIgnoreCase(name);
                    if (match) exact++;
                    if (!baseline) assertThat(row.get("exactName").booleanValue()).isEqualTo(match);
                }
                System.out.printf("PROBE %s %s %s exact=%d size=%d%n", game, locale, name, exact, rows.size());
                if (baseline || name.startsWith("NO_")) {
                    assertThat(rows.size()).isZero();
                } else if (name.equals("Strike")) {
                    assertThat(exact).isEqualTo(game.equals("STS1") ? 4 : 5);
                } else {
                    assertThat(exact).isOne();
                }
            }
        }
    }

    // Reproduce name matching, exact-first ranking and the 10-result cap for these inputs.
    // This does not test SQL collation, prompt routing, or answer generation.
    private CardSearchTool withLocalNames(String game) throws Exception {
        Path path = Path.of(System.getProperty("spire.archive"), "data", game.toLowerCase(Locale.ROOT));
        var names = new HashMap<String, List<CardInfo>>();
        names.put("zh", new ArrayList<>());
        names.put("en", new ArrayList<>());
        var zh = json.readTree(Files.readString(path.resolve("localization/zh.json"))).get("cards");
        for (var card : json.readTree(Files.readString(path.resolve("cards.json")))) {
            String id = card.get("id").stringValue();
            for (String locale : names.keySet()) {
                var translation = locale.equals("zh") ? zh.get(id) : card;
                if (translation == null || translation.get("name") == null) continue;
                names.get(locale).add(new CardInfo(game, id, translation.get("name").stringValue(),
                        null, null, card.get("color").stringValue(), null, null, null, null, null));
            }
        }
        var repo = mock(CardRepository.class);
        when(repo.searchByName(eq(game), anyString(), anyString())).thenAnswer(invocation -> {
            String key = invocation.getArgument(2);
            String locale = invocation.getArgument(1);
            return names.get(locale).stream()
                    .filter(row -> row.name().toLowerCase(Locale.ROOT).contains(key.toLowerCase(Locale.ROOT)))
                    .sorted(Comparator.comparing((CardInfo row) -> !row.name().equalsIgnoreCase(key))
                            .thenComparing(CardInfo::name).thenComparing(CardInfo::externalId))
                    .limit(10).toList();
        });
        return new CardSearchTool(new CardService(repo), json);
    }
}
