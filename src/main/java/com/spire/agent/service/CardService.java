package com.spire.agent.service;

import com.spire.agent.model.CardInfo;
import com.spire.agent.repository.CardRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;

@Service
public class CardService {
    private final CardRepository repository;

    public CardService(CardRepository repository) {
        this.repository = repository;
    }

    public List<CardInfo> searchByName(String gameCode, String locale, String keyword) {
        String game = required(gameCode, "gameCode").toUpperCase(Locale.ROOT);
        String language = required(locale, "locale").toLowerCase(Locale.ROOT);
        if (!game.equals("STS1") && !game.equals("STS2")) {
            throw new IllegalArgumentException("gameCode must be STS1 or STS2");
        }
        if (!language.equals("zh") && !language.equals("en")) {
            throw new IllegalArgumentException("locale must be zh or en");
        }
        return repository.searchByName(game, language, required(keyword, "keyword"));
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.strip();
    }
}
