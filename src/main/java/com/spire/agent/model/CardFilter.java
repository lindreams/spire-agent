package com.spire.agent.model;

/**
 * Optional card filters. Null means unspecified. Costs are inclusive; negative
 * special codes are queried separately from fixed energy costs.
 */
public record CardFilter(
        String color, String cardType, String rarity, String target,
        Integer costMin, Integer costMax, Integer costCode, Integer starCost,
        Integer limit, Integer offset
) {
}
