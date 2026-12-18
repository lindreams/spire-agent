package com.spire.agent.service;

import com.spire.agent.model.CardDetail;
import com.spire.agent.model.CardFilter;
import com.spire.agent.model.CardInfo;
import com.spire.agent.model.CardPage;
import com.spire.agent.repository.CardRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Service
public class CardService {
    private final CardRepository repository;

    public CardService(CardRepository repository) {
        this.repository = repository;
    }

    public static class InvalidCardArgument extends IllegalArgumentException {
        private InvalidCardArgument(String message) {
            super(message);
        }
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new InvalidCardArgument(field + " must not be blank");
        }
        return value.strip();
    }

    private static String normalizeGame(String gameCode) {
        String game = required(gameCode, "gameCode").toUpperCase(Locale.ROOT);
        if (!game.equals("STS1") && !game.equals("STS2")) {
            throw new InvalidCardArgument("gameCode must be STS1 or STS2");
        }
        return game;
    }

    private static String normalizeLocale(String locale) {
        String language = required(locale, "locale").toLowerCase(Locale.ROOT);
        if (!language.equals("zh") && !language.equals("en")) {
            throw new InvalidCardArgument("locale must be zh or en");
        }
        return language;
    }

    public List<CardInfo> searchByName(String gameCode, String locale, String keyword) {
        return repository.searchByName(normalizeGame(gameCode), normalizeLocale(locale), required(keyword, "keyword"));
    }

    private static String optionalText(String value, String field) {
        if (value == null) return null;
        String text = required(value, field);
        if (text.indexOf(0) >= 0) throw new InvalidCardArgument(field + " contains a null character");
        return text;
    }

    public CardPage filterCards(String gameCode, String locale, CardFilter filter) {
        String game = normalizeGame(gameCode);
        String language = normalizeLocale(locale);
        if (filter == null) throw new InvalidCardArgument("filter is required");

        int limit = filter.limit() == null ? 10 : filter.limit();
        int offset = filter.offset() == null ? 0 : filter.offset();
        if (limit < 1 || limit > 50 || offset < 0) {
            throw new InvalidCardArgument("limit must be 1..50 and offset must be non-negative");
        }
        Integer min = filter.costMin(), max = filter.costMax(), code = filter.costCode();
        if ((min != null && min < 0) || (max != null && max < 0)
                || (min != null && max != null && min > max)) {
            throw new InvalidCardArgument("expected 0 <= costMin <= costMax");
        }
        if (code != null && (min != null || max != null || (code != -1 && code != -2))) {
            throw new InvalidCardArgument("costCode must be -1 or -2 and cannot be combined with a cost range");
        }
        if (filter.starCost() != null && filter.starCost() < 0) {
            throw new InvalidCardArgument("starCost must be non-negative");
        }
        String color = optionalText(filter.color(), "color");
        var normalized = new CardFilter(
                color == null ? null : color.toLowerCase(Locale.ROOT),
                optionalText(filter.cardType(), "cardType"), optionalText(filter.rarity(), "rarity"),
                optionalText(filter.target(), "target"), min, max, code, filter.starCost(), limit, offset);
        return repository.filterCards(game, language, normalized);
    }

    public Optional<CardDetail> getCard(String gameCode, String externalId, String locale) {
        String id = required(externalId, "externalId");
        if (id.indexOf(0) >= 0) {
            throw new InvalidCardArgument("externalId contains a null character");
        }
        return repository.findByExternalId(normalizeGame(gameCode), id, normalizeLocale(locale));
    }
}
