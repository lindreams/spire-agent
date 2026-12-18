package com.spire.agent.model;

import java.util.List;

/** Compact candidates; use the returned ID for a separate detail query. */
public record CardPage(
        String gameCode, String requestedLocale, int total, int limit, int offset,
        boolean hasMore, List<Item> items
) {
    public record Item(
            String externalId, String name, String resolvedLocale, String color,
            String cardType, String rarity, String target, Integer cost, Integer starCost
    ) {}
}
