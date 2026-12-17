package com.spire.agent.model;

public record CardInfo(
        String gameCode,
        String externalId,
        String name,
        String cardType,
        String rarity,
        String color,
        Integer cost,
        Integer damage,
        Integer block,
        String description,
        String upgradeDescription
) {
}