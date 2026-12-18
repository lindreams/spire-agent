package com.spire.agent;

import com.spire.agent.model.CardFilter;
import com.spire.agent.model.CardPage;
import com.spire.agent.service.CardService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;

import static org.assertj.core.api.Assertions.assertThat;

/** Read-only integration tests against the original 360/577-card PostgreSQL fixture. */
@SpringBootTest
@Transactional(readOnly = true)
class CardFilterDatabaseTests {
    @Autowired CardService service;

    private CardPage attacks(String game, int offset) {
        return service.filterCards(game, "zh",
                new CardFilter("ironclad", "Attack", null, null, 1, 1, null, null, 10, offset));
    }

    @Test
    void pagingPreservesDistinctCardsAndCountsAcrossGames() {
        for (String game : new String[]{"STS1", "STS2"}) {
            int total = game.equals("STS1") ? 15 : 20;
            var first = attacks(game, 0);
            var second = attacks(game, 10);
            var beyond = attacks(game, 20);
            assertThat(first.total()).isEqualTo(total);
            assertThat(first.items()).hasSize(10);
            assertThat(first.hasMore()).isTrue();
            assertThat(second.hasMore()).isFalse();
            assertThat(beyond.total()).isEqualTo(total);
            assertThat(beyond.items()).isEmpty();
            var ids = new HashSet<String>();
            for (var page : new CardPage[]{first, second}) {
                for (var item : page.items()) {
                    assertThat(item.cost()).isEqualTo(1);
                    assertThat(item.color()).isEqualTo("ironclad");
                    assertThat(item.cardType()).isEqualTo("Attack");
                    assertThat(ids.add(item.externalId())).isTrue();
                }
            }
            assertThat(ids).hasSize(total);
            assertThat(attacks(game, 0)).isEqualTo(first);
        }
    }

    @Test
    void combinesTargetTypeAndRarity() {
        var page = service.filterCards("STS1", "en",
                new CardFilter("IRONCLAD", "attack", "common", "enemy", 1, 1, null, null, 10, 0));
        assertThat(page.items()).extracting(CardPage.Item::externalId).containsExactlyInAnyOrder(
                "BODY_SLAM", "HEADBUTT", "IRON_WAVE", "POMMEL_STRIKE", "TWIN_STRIKE", "WILD_STRIKE");
    }

    @Test
    void keepsFixedCostsSpecialCodesAndStarCostsSeparate() {
        var free = new CardFilter(null, null, null, null, null, 0, null, null, null, null);
        var special = new CardFilter(null, null, null, null, null, null, -2, null, null, null);
        var stars = new CardFilter(null, null, null, null, null, null, null, 1, null, null);
        assertThat(service.filterCards("STS1", "en", free).total()).isEqualTo(68);
        assertThat(service.filterCards("STS2", "en", free).total()).isEqualTo(105);
        assertThat(service.filterCards("STS1", "en", special).total()).isEqualTo(20);
        assertThat(service.filterCards("STS2", "en", special).total()).isZero();
        assertThat(service.filterCards("STS2", "en", stars).items()).extracting(CardPage.Item::externalId)
                .containsExactlyInAnyOrder("CLOAK_OF_STARS", "CRESCENT_SPEAR");
    }

    @Test
    void missingTranslationRetainsCardAndShowsActualLocale() {
        var page = service.filterCards("STS1", "zh",
                new CardFilter("defect", "Skill", "Uncommon", null, 1, 1, null, null, 50, 0));
        assertThat(page.items()).filteredOn(item -> item.externalId().equals("IMPULSE"))
                .extracting(CardPage.Item::resolvedLocale).containsExactly("en");
    }
}
