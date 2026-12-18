package com.spire.agent.repository;

import com.spire.agent.model.CardInfo;
import com.spire.agent.model.CardFilter;
import com.spire.agent.model.CardPage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import com.spire.agent.model.CardDetail;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.core.JacksonException;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Optional;

import java.util.List;

@Repository
public class CardRepository {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public CardRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<CardInfo> searchByName(
            String gameCode,
            String locale,
            String keyword
    ) {

        String sql = """
                SELECT
                    c.game_code,
                    c.external_id,
                    t.name,
                    c.card_type,
                    c.rarity,
                    c.color,
                    c.cost,
                    c.damage,
                    c.block,
                    t.description,
                    t.upgrade_description
                FROM cards c
                JOIN card_translations t
                    ON c.id = t.card_id
                WHERE c.game_code = ?
                  AND t.locale = ?
                  AND t.name ILIKE ? ESCAPE '!'
                ORDER BY
                    CASE WHEN LOWER(t.name) = LOWER(?) THEN 0 ELSE 1 END,
                    t.name, c.external_id
                LIMIT 10
                """;

        String literal = keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_");
        return jdbcTemplate.query(
                sql,
                (rs, rowNum) -> new CardInfo(
                        rs.getString("game_code"),
                        rs.getString("external_id"),
                        rs.getString("name"),
                        rs.getString("card_type"),
                        rs.getString("rarity"),
                        rs.getString("color"),
                        rs.getObject("cost", Integer.class),
                        rs.getObject("damage", Integer.class),
                        rs.getObject("block", Integer.class),
                        rs.getString("description"),
                        rs.getString("upgrade_description")
                ),
                gameCode,
                locale,
                "%" + literal + "%",
                keyword
        );
    }

    /** Receives the normalized filter from CardService. All user values are bound parameters. */
    public CardPage filterCards(String game, String locale, CardFilter f) {
        var clauses = new ArrayList<String>();
        var params = new ArrayList<Object>();
        clauses.add("game_code = ?");
        params.add(game);
        if (f.color() != null) { clauses.add("color = ?"); params.add(f.color()); }
        if (f.cardType() != null) { clauses.add("LOWER(card_type) = LOWER(?)"); params.add(f.cardType()); }
        if (f.rarity() != null) { clauses.add("LOWER(rarity) = LOWER(?)"); params.add(f.rarity()); }
        if (f.target() != null) { clauses.add("LOWER(target) = LOWER(?)"); params.add(f.target()); }
        if (f.costCode() != null) { clauses.add("cost = ?"); params.add(f.costCode()); }
        if (f.costMin() != null || f.costMax() != null) {
            // An upper bound alone must not include X, unplayable codes or NULL.
            clauses.add("cost >= ?");
            params.add(f.costMin() == null ? 0 : f.costMin());
            if (f.costMax() != null) { clauses.add("cost <= ?"); params.add(f.costMax()); }
        }
        if (f.starCost() != null) { clauses.add("star_cost = ?"); params.add(f.starCost()); }

        // Count and page share one snapshot. Even an empty page retains its true total.
        String sql = """
                WITH matched AS (
                    SELECT id, external_id FROM cards WHERE %s
                ), page_rows AS (
                    SELECT id FROM matched ORDER BY external_id LIMIT ? OFFSET ?
                )
                SELECT totals.total, c.external_id, c.color, c.card_type, c.rarity,
                       c.target, c.cost, c.star_cost,
                       COALESCE(t.name, en.name) AS name,
                       COALESCE(t.locale, en.locale) AS resolved_locale
                FROM (SELECT COUNT(*) AS total FROM matched) totals
                LEFT JOIN page_rows p ON 1 = 1
                LEFT JOIN cards c ON c.id = p.id
                LEFT JOIN card_translations t ON t.card_id = c.id AND t.locale = ?
                LEFT JOIN card_translations en ON en.card_id = c.id AND en.locale = 'en'
                ORDER BY c.external_id
                """.formatted(String.join(" AND ", clauses));
        params.add(f.limit());
        params.add(f.offset());
        params.add(locale);
        return jdbcTemplate.query(sql, rs -> {
            var items = new ArrayList<CardPage.Item>();
            int total = 0;
            while (rs.next()) {
                total = rs.getInt("total");
                String id = rs.getString("external_id");
                if (id == null) continue; // Empty page: count row only.
                items.add(new CardPage.Item(id, rs.getString("name"), rs.getString("resolved_locale"),
                        rs.getString("color"), rs.getString("card_type"), rs.getString("rarity"),
                        rs.getString("target"), rs.getObject("cost", Integer.class),
                        rs.getObject("star_cost", Integer.class)));
            }
            return new CardPage(game, locale, total, f.limit(), f.offset(),
                    (long) f.offset() + items.size() < total, List.copyOf(items));
        }, params.toArray());
    }

    private List<String> readStringArray(
            ResultSet rs,
            String column
    ) throws SQLException {

        Array sqlArray = rs.getArray(column);

        if (sqlArray == null) {
            return List.of();
        }

        try {
            Object[] values = (Object[]) sqlArray.getArray();

            return Arrays.stream(values)
                    .map(value -> (String) value)
                    .toList();

        } finally {
            sqlArray.free();
        }
    }

    private JsonNode readJson(
            ResultSet rs,
            String column
    ) throws SQLException {

        String json = rs.getString(column);

        if (json == null) {
            return null;
        }

        try {
            return objectMapper.readTree(json);
        } catch (JacksonException e) {
            throw new SQLException(
                    "Failed to parse JSON column: " + column,
                    e
            );
        }
    }

    public Optional<CardDetail> findByExternalId(
            String gameCode,
            String externalId,
            String locale
    ) {

        String sql = """
            SELECT
                c.game_code,
                c.external_id,
                c.card_type,
                c.rarity,
                c.color,
                c.target,
                c.cost,
                c.star_cost,
                c.damage,
                c.block,
                c.image_url,
                c.tags,
                c.keywords,
                c.vars AS vars_json,
                c.upgrade AS upgrade_json,
                c.variants AS variants_json,

                t.name, t.description, t.upgrade_description, t.description_template,
                t.locale AS resolved_locale
            FROM cards c
            LEFT JOIN LATERAL (
                SELECT name, description, upgrade_description, description_template, locale
                FROM card_translations
                WHERE card_id = c.id AND locale IN (?, 'en')
                ORDER BY (locale = ?) DESC
                LIMIT 1
            ) t ON true
            WHERE c.game_code = ?
              AND c.external_id = ?
            """;

        return jdbcTemplate.query(
                sql,
                rs -> {
                    if (!rs.next()) {
                        return Optional.empty();
                    }

                    return Optional.of(new CardDetail(
                            rs.getString("game_code"),
                            rs.getString("external_id"),
                            rs.getString("name"),

                            rs.getString("card_type"),
                            rs.getString("rarity"),
                            rs.getString("color"),
                            rs.getString("target"),

                            rs.getObject("cost", Integer.class),
                            rs.getObject("star_cost", Integer.class),
                            rs.getObject("damage", Integer.class),
                            rs.getObject("block", Integer.class),

                            rs.getString("image_url"),

                            readStringArray(rs, "tags"),
                            readStringArray(rs, "keywords"),

                            readJson(rs, "vars_json"),
                            readJson(rs, "upgrade_json"),
                            readJson(rs, "variants_json"),

                            rs.getString("description"),
                            rs.getString("upgrade_description"),
                            rs.getString("description_template"),

                            locale,
                            rs.getString("resolved_locale"),
                            "en".equals(rs.getString("resolved_locale")) && !"en".equals(locale)
                    ));
                },
                locale, locale,
                gameCode,
                externalId
        );
    }
}
