package com.spire.agent;

import com.spire.agent.model.CardInfo;
import com.spire.agent.service.CardService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// Requires the imported local PostgreSQL card dataset. No fixtures or writes.
@SpringBootTest
class CardSearchTests {
    @Autowired CardService service;

    @Test
    void findsLocalizedNamesAndNormalizesInput() {
        assertThat(service.searchByName(" sts1 ", "ZH", " 冲刺 "))
                .extracting(CardInfo::externalId).containsExactly("DASH");
        assertThat(service.searchByName("STS2", "en", "dAsH"))
                .extracting(CardInfo::name).containsExactly("Dash");
        assertThat(service.searchByName("STS1", "zh", "Dash")).isEmpty();
    }

    @Test
    void isolatesGames() {
        assertThat(service.searchByName("STS1", "en", "Neurosurge")).isEmpty();
        assertThat(service.searchByName("STS2", "en", "Neurosurge"))
                .extracting(CardInfo::gameCode).containsExactly("STS2");
    }

    @Test
    void ranksExactMatchesBeforeSubstringsAndLimitsResults() {
        var names = service.searchByName("STS1", "en", "sTrIkE").stream().map(CardInfo::name).toList();
        assertThat(names).hasSize(10).startsWith("Strike", "Strike", "Strike", "Strike")
                .contains("Pommel Strike").allMatch(name -> name.contains("Strike"));
    }

    @Test
    void preservesNullNumbersAndZero() {
        var curse = service.searchByName("STS2", "en", "Ascender's Bane").getFirst();
        assertThat(curse.cost()).isNull();
        assertThat(curse.damage()).isNull();
        assertThat(curse.block()).isNull();
        assertThat(service.searchByName("STS1", "en", "Anger").getFirst().cost()).isZero();
    }

    @Test
    void treatsWildcardsAsLiteralText() {
        assertThat(service.searchByName("STS1", "en", "%")).isEmpty();
        assertThat(service.searchByName("STS1", "en", "_")).isEmpty();
    }

    @Test
    void rejectsInvalidArguments() {
        assertThatIllegalArgumentException().isThrownBy(() -> service.searchByName(null, "zh", "冲刺"));
        assertThatIllegalArgumentException().isThrownBy(() -> service.searchByName("STS1", "fr", "Dash"));
        assertThatIllegalArgumentException().isThrownBy(() -> service.searchByName("STS1", "en", "  "));
    }

    @Test
    void handlesSearchAndBadRequests(@Autowired WebApplicationContext context) throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();
        String url = "/api/cards/search?gameCode={game}&locale=en&keyword={keyword}";
        mvc.perform(get(url, "STS1", "Dash")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].damage").value(10)).andExpect(jsonPath("$[0].block").value(10));
        mvc.perform(get(url, "STS2", "NoSuchCardXYZ")).andExpect(status().isOk()).andExpect(content().json("[]"));
        mvc.perform(get(url, "STS3", "Dash")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/cards/search")).andExpect(status().isBadRequest());
    }
}
