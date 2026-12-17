CREATE TABLE cards (
                       id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,

                       game_code VARCHAR(10) NOT NULL
                           CHECK (game_code IN ('STS1', 'STS2')),

                       external_id TEXT NOT NULL,

                       card_type TEXT,
                       rarity TEXT,
                       color TEXT,
                       target TEXT,

                       cost INTEGER,
                       star_cost INTEGER,

                       damage INTEGER,
                       block INTEGER,

                       image_url TEXT,

                       tags TEXT[] NOT NULL DEFAULT '{}',
                       keywords TEXT[] NOT NULL DEFAULT '{}',

                       vars JSONB,
                       upgrade JSONB,
                       variants JSONB,

                       raw_data JSONB NOT NULL,

                       CONSTRAINT uq_cards_game_external
                           UNIQUE (game_code, external_id)
);

CREATE INDEX idx_cards_filter
    ON cards (game_code, color, card_type, cost);


CREATE TABLE card_translations (
                                   card_id BIGINT NOT NULL,

                                   locale VARCHAR(10) NOT NULL,

                                   name TEXT NOT NULL,
                                   description TEXT,
                                   upgrade_description TEXT,
                                   description_template TEXT,

                                   PRIMARY KEY (card_id, locale),

                                   FOREIGN KEY (card_id)
                                       REFERENCES cards(id)
                                       ON DELETE CASCADE
);

CREATE INDEX idx_card_translations_name
    ON card_translations (locale, name);