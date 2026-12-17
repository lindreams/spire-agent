package com.spire.agent.repository;

import com.spire.agent.model.CardInfo;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class CardRepository {

    private final JdbcTemplate jdbcTemplate;

    public CardRepository(JdbcTemplate jdbcTemplate) {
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
}
