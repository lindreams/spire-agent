package com.spire.agent;

import com.spire.agent.model.CardFilter;
import com.spire.agent.repository.CardRepository;
import com.spire.agent.service.CardService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CardFilterTests {
    private final ResultSet rows = mock(ResultSet.class);
    private String statement;
    private List<Object> bindings;

    private final JdbcTemplate jdbc = new JdbcTemplate() {
        @Override
        public <T> T query(String sql, ResultSetExtractor<T> extractor, Object... args) {
            statement = sql;
            bindings = List.of(args);
            try {
                return extractor.extractData(rows);
            } catch (SQLException e) {
                throw new AssertionError(e);
            }
        }
    };
    private final CardService service = new CardService(new CardRepository(jdbc, new ObjectMapper()));

    private static CardFilter costs(Integer min, Integer max, Integer code, Integer star) {
        return new CardFilter(null, null, null, null, min, max, code, star, null, null);
    }

    @Test
    void bindsUserTextAndNormalizesInputs() {
        String value = "x' OR 1=1 --";
        var filter = new CardFilter(" IRONCLAD ", " Attack ", value, "Enemy", 1, 2, null, 0, 5, 10);
        var page = service.filterCards(" sts1 ", " ZH ", filter);
        assertThat(statement).doesNotContain(value);
        assertThat(bindings).containsExactly("STS1", "ironclad", "Attack", value, "Enemy", 1, 2, 0, 5, 10, "zh");
        assertThat(page.gameCode()).isEqualTo("STS1");
    }

    @Test
    void rejectsBadBoundsAndConflictingCostModesBeforeQuery() {
        for (var filter : List.of(costs(-1, null, null, null), costs(3, 2, null, null),
                costs(null, -1, null, null), costs(null, 2, -1, null), costs(0, null, -2, null),
                costs(null, null, 0, null), costs(null, null, -3, null), costs(null, null, null, -1))) {
            assertThatThrownBy(() -> service.filterCards("STS1", "zh", filter))
                    .isInstanceOf(CardService.InvalidCardArgument.class);
        }
        assertThat(statement).isNull();
    }

    @Test
    void rejectsBadScopeAndPagination() {
        var empty = costs(null, null, null, null);
        assertThatThrownBy(() -> service.filterCards("STS3", "zh", empty))
                .isInstanceOf(CardService.InvalidCardArgument.class);
        assertThatThrownBy(() -> service.filterCards("STS1", "fr", empty))
                .isInstanceOf(CardService.InvalidCardArgument.class);
        assertThatThrownBy(() -> service.filterCards("STS1", "zh", null))
                .isInstanceOf(CardService.InvalidCardArgument.class);
        for (var filter : List.of(
                new CardFilter(" ", null, null, null, null, null, null, null, null, null),
                new CardFilter(null, null, null, null, null, null, null, null, 0, 0),
                new CardFilter(null, null, null, null, null, null, null, null, 51, 0),
                new CardFilter(null, null, null, null, null, null, null, null, 2, -1))) {
            assertThatThrownBy(() -> service.filterCards("STS1", "zh", filter))
                    .isInstanceOf(CardService.InvalidCardArgument.class);
        }
        assertThat(statement).isNull();
    }

    @Test
    void upperBoundAloneExcludesSpecialCodes() {
        var page = service.filterCards("STS2", "en", costs(null, 0, null, null));
        assertThat(bindings).containsExactly("STS2", 0, 0, 10, 0, "en");
        assertThat(page.limit()).isEqualTo(10);
        assertThat(page.offset()).isZero();
    }

    @Test
    void emptyPageKeepsTotalAndNeverCreatesAFakeCard() throws Exception {
        when(rows.next()).thenReturn(true, false);
        when(rows.getInt("total")).thenReturn(15);
        var page = service.filterCards("STS1", "zh",
                new CardFilter("ironclad", "Attack", null, null, 1, 1, null, null, 10, 20));
        assertThat(page.total()).isEqualTo(15);
        assertThat(page.items()).isEmpty();
        assertThat(page.hasMore()).isFalse();
    }

    @Test
    void mapsNullEnergyCostSeparatelyFromStarCost() throws Exception {
        when(rows.next()).thenReturn(true, false);
        when(rows.getInt("total")).thenReturn(2);
        when(rows.getString("external_id")).thenReturn("SAMPLE");
        when(rows.getString("resolved_locale")).thenReturn("en");
        when(rows.getObject("star_cost", Integer.class)).thenReturn(1);
        var page = service.filterCards("STS2", "zh",
                new CardFilter(null, null, null, null, null, null, null, 1, 1, 0));
        assertThat(page.hasMore()).isTrue();
        assertThat(page.items().getFirst().cost()).isNull();
        assertThat(page.items().getFirst().starCost()).isEqualTo(1);
        assertThat(page.items().getFirst().resolvedLocale()).isEqualTo("en");
    }
}
