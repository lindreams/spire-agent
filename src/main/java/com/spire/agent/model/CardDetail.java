package com.spire.agent.model;

import tools.jackson.databind.JsonNode;

import java.util.List;

public record CardDetail(
    String gameCode,
    String externalId,
    String name,

    String cardType,
    String rarity,
    String color,
    String target,

    Integer cost,
    Integer starCost,
    Integer damage,
    Integer block,

    String imageUrl,

    List<String> tags,
    List<String> keywords,

    JsonNode vars,
    JsonNode upgrade,
    JsonNode variants,

    String description,
    String upgradeDescription,
    String descriptionTemplate,

    String requestedLocale,
    String resolvedLocale,
    boolean translationFallback
) {

}
