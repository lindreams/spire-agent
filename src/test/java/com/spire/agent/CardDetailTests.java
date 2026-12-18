package com.spire.agent;

import com.spire.agent.repository.CardRepository;
import com.spire.agent.service.CardService;
import com.spire.agent.tool.CardDetailTool;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

// Read-only checks against the same imported dataset as CardSearchTests.
@SpringBootTest
class CardDetailTests {
    @Autowired CardService service;
    @Autowired CardDetailTool tool;
    @Autowired ObjectMapper mapper;

    private static final String BASH = """
            {"gameCode":" sts1 ","externalId":" BASH ","locale":"ZH"}
            """;

    @Test
    void serializesLocalizedDetailWithoutMixingTranslations() {
        var result = mapper.readTree(tool.execute(BASH));
        assertThat(result.get("found").booleanValue()).isTrue();
        var card = result.get("card");
        assertThat(card.get("name").stringValue()).isEqualTo("痛击");
        assertThat(card.get("description").stringValue()).contains("伤害");
        assertThat(card.get("requestedLocale").stringValue()).isEqualTo("zh");
        assertThat(card.get("resolvedLocale").stringValue()).isEqualTo("zh");
        assertThat(card.get("translationFallback").booleanValue()).isFalse();
        assertThat(card.get("upgradeDescription").isNull()).isTrue();
        assertThat(card.at("/upgrade/damage").stringValue()).isEqualTo("+2");
        assertThat(card.has("raw_data") || card.has("rawData")).isFalse();
        var english = service.getCard("STS1", "BASH", "en").orElseThrow();
        assertThat(english.upgradeDescription()).contains("10 damage");
        assertThat(english.translationFallback()).isFalse();
    }

    @Test
    void isolatesSameIdAndMapsStructuredData() {
        assertThat(service.getCard("STS1", "BASH", "zh").orElseThrow().vars()).isNull();
        var bash = service.getCard("STS2", "BASH", "zh").orElseThrow();
        assertThat(bash.gameCode()).isEqualTo("STS2");
        assertThat(bash.vars().get("damage").intValue()).isEqualTo(8);
        assertThat(bash.upgrade().get("damage").intValue()).isEqualTo(2);
        var strike = service.getCard("STS2", "MINION_STRIKE", "en").orElseThrow();
        assertThat(strike.tags()).containsExactly("Strike", "Minion");
        assertThat(strike.keywords()).containsExactly("Exhaust");
        assertThat(service.getCard("STS2", "MAD_SCIENCE", "en").orElseThrow()
                .variants().at("/Power/riders").isArray()).isTrue();
    }

    @Test
    void fallsBackToEnglishWhenChineseRowIsMissing() {
        var card = service.getCard("STS1", "IMPULSE", "zh").orElseThrow();
        assertThat(card.requestedLocale()).isEqualTo("zh");
        assertThat(card.resolvedLocale()).isEqualTo("en");
        assertThat(card.translationFallback()).isTrue();
        assertThat(card.name()).isEqualTo("Impulse");
    }

    @Test
    void distinguishesNullFromZero() {
        assertThat(service.getCard("STS2", "ASCENDERS_BANE", "en").orElseThrow().cost()).isNull();
        assertThat(service.getCard("STS1", "ANGER", "en").orElseThrow().cost()).isZero();
    }

    @Test
    void missingCardIsNotAnArgumentError() {
        var result = mapper.readTree(tool.execute(BASH.replace("BASH", "NO_SUCH_CARD_XYZ_999")));
        assertThat(result.get("found").booleanValue()).isFalse();
        assertThat(result.has("error")).isFalse();
    }

    @Test
    void rejectsMalformedMissingAndInvalidArguments() {
        for (String input : new String[]{null, "", "{", "[]", "null", "{}", BASH + "{}",
                BASH.replace("sts1", "sts3"), BASH.replace("ZH", "fr"), BASH.replace("BASH", ""),
                BASH.replace("\" BASH \"", "123"), BASH.replace("\"ZH\"", "null")}) {
            var result = mapper.readTree(tool.execute(input));
            assertThat(result.path("error").stringValue()).as(input).isEqualTo("INVALID_ARGUMENT");
            assertThat(result.has("found")).isFalse();
        }
    }

    @Test
    void propagatesDatabaseAndInternalFailures() {
        var repository = mock(CardRepository.class);
        var isolated = new CardDetailTool(new CardService(repository), mapper);
        var outage = new CannotGetJdbcConnectionException("simulated outage");
        var bug = new IllegalArgumentException("simulated mapping bug");
        when(repository.findByExternalId("STS1", "BASH", "zh")).thenThrow(outage, bug);
        assertThatThrownBy(() -> isolated.execute(BASH)).isSameAs(outage);
        assertThatThrownBy(() -> isolated.execute(BASH)).isSameAs(bug);
    }
}
