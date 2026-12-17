package com.spire.agent.importer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Locale;

/** Standalone command. No Spring application context is started. */
public final class CardImporter {
    // RETURNING restricts translations to this input, including on repeated runs.
    private static final String IMPORT = """
            WITH source AS (
                SELECT ?::text AS game, ?::jsonb AS deck, ?::jsonb -> 'cards' AS zh
            ), input AS (
                SELECT game, card, CASE WHEN game = 'STS1' THEN card ELSE card->'vars' END AS stats
                FROM source CROSS JOIN LATERAL jsonb_array_elements(deck) AS items(card)
            ), saved AS (
                INSERT INTO cards (game_code, external_id, card_type, rarity, color, target,
                    cost, star_cost, damage, block, image_url, tags, keywords, vars, upgrade, variants, raw_data)
                SELECT game, card->>'id', card->>'type', card->>'rarity', card->>'color', card->>'target',
                    (card->>'cost')::integer, (card->>'star_cost')::integer,
                    (stats->>'damage')::integer, (stats->>'block')::integer, card->>'image_url',
                    ARRAY(SELECT jsonb_array_elements_text(card->'tags')),
                    ARRAY(SELECT jsonb_array_elements_text(card->'keywords')),
                    card->'vars', card->'upgrade', card->'variants', card
                FROM input
                ON CONFLICT (game_code, external_id) DO UPDATE SET
                    card_type = excluded.card_type, rarity = excluded.rarity, color = excluded.color,
                    target = excluded.target, cost = excluded.cost, star_cost = excluded.star_cost,
                    damage = excluded.damage, block = excluded.block, image_url = excluded.image_url,
                    tags = excluded.tags, keywords = excluded.keywords, vars = excluded.vars,
                    upgrade = excluded.upgrade, variants = excluded.variants, raw_data = excluded.raw_data
                RETURNING id, external_id, raw_data
            ), translated AS (
                INSERT INTO card_translations (card_id, locale, name, description,
                    upgrade_description, description_template)
                SELECT id, 'en', raw_data->>'name', raw_data->>'description',
                    raw_data #>> '{upgrade,description}', raw_data->>'description_template'
                FROM saved
                UNION ALL
                SELECT id, 'zh', entry->>'name', entry->>'description', entry->>'upgradeDescription', NULL
                FROM saved JOIN source ON true
                CROSS JOIN LATERAL (SELECT zh->external_id AS entry) AS matched
                WHERE entry IS NOT NULL
                ON CONFLICT (card_id, locale) DO UPDATE SET
                    name = excluded.name, description = excluded.description,
                    upgrade_description = excluded.upgrade_description,
                    description_template = excluded.description_template
                RETURNING locale
            )
            SELECT (SELECT count(*) FROM saved) AS cards,
                   count(*) FILTER (WHERE locale = 'en') AS en,
                   count(*) FILTER (WHERE locale = 'zh') AS zh_count,
                   (SELECT jsonb_typeof(zh) FROM source) AS zh_type
            FROM translated
            """;

    public static void main(String[] args) throws Exception {
        Path root = Path.of(required("SPIRE_DATA_DIR"));
        String url = System.getenv("SPIRE_JDBC_URL");
        if (url == null) {
            url = "jdbc:postgresql://localhost:5432/" + required("POSTGRES_DB");
        }
        try (Connection connection = DriverManager.getConnection(url,
                required("POSTGRES_USER"), required("POSTGRES_PASSWORD"))) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(IMPORT)) {
                for (String game : new String[]{"STS1", "STS2"}) {
                    Path directory = root.resolve(game.toLowerCase(Locale.ROOT));
                    statement.setString(1, game);
                    statement.setString(2, Files.readString(directory.resolve("cards.json")));
                    statement.setString(3, Files.readString(directory.resolve("localization/zh.json")));
                    try (var rows = statement.executeQuery()) {
                        rows.next();
                        if (rows.getInt("cards") == 0 || !"object".equals(rows.getString("zh_type"))) {
                            throw new SQLException("Invalid card or localization input for " + game);
                        }
                        System.out.printf("%s pending: cards=%d en=%d zh=%d%n", game,
                                rows.getInt("cards"), rows.getInt("en"), rows.getInt("zh_count"));
                    }
                }
                connection.commit();
            } catch (Exception failure) {
                connection.rollback();
                throw failure;
            }
        }
        System.out.println("Card import committed.");
    }

    private static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing environment variable " + key);
        }
        return value;
    }
}
