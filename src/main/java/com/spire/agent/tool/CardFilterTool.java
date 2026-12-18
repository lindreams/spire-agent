package com.spire.agent.tool;

import com.spire.agent.model.CardFilter;
import com.spire.agent.model.CardPage;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JsonNode;
import tools.jackson.core.JacksonException;
import com.spire.agent.service.CardService;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class CardFilterTool implements AgentTool{

    private final CardService cardService;
    private final ObjectMapper objectMapper;

    public CardFilterTool(CardService cardService,
                          ObjectMapper objectMapper) {
        this.cardService = cardService;
        this.objectMapper = objectMapper;
    }

    @Override
    public ToolSpecification specification() {
        return ToolSpecification.builder()
                .name("filter_cards")
                .description("""
                    根据结构化条件组合筛选卡牌。
                    适用于按职业、牌池、类型、稀有度、费用、
                    作用目标等条件查找卡牌或统计数量。
                    支持多个条件同时使用，未指定的条件不要填写。
                    按名称搜索请使用 search_cards，
                    查询指定卡牌的完整详情请使用 get_card。
                    当前不支持按卡牌效果或流派筛选。
                    返回分页候选列表及符合条件的总数量。
                    """)
                .parameters(
                        JsonObjectSchema.builder()
                                .addEnumProperty(
                                        "gameCode",
                                        List.of("STS1", "STS2"),
                                        "游戏代际"
                                )
                                .addEnumProperty(
                                        "locale",
                                        List.of("zh", "en"),
                                        "返回语言，中文为zh，英文为en"
                                )
                                .addEnumProperty(
                                        "color",
                                        List.of(
                                                "ironclad", "silent",
                                                "defect", "watcher",
                                                "necrobinder", "regent",
                                                "colorless", "curse",
                                                "event", "quest",
                                                "status", "token"
                                        ),
                                        "职业或牌池，例如铁甲战士为ironclad，无色为colorless"
                                )
                                .addEnumProperty(
                                        "cardType",
                                        List.of(
                                                "Attack", "Skill", "Power",
                                                "Curse", "Status", "Quest"
                                        ),
                                        "卡牌类型，攻击、技能、能力、诅咒、状态或任务"
                                )
                                .addEnumProperty(
                                        "rarity",
                                        List.of(
                                                "Basic", "Common", "Uncommon",
                                                "Rare", "Special", "Ancient",
                                                "Curse", "Quest", "Status", "Token"
                                        ),
                                        "卡牌稀有度"
                                )
                                .addStringProperty(
                                        "target",
                                        "作用目标，使用对应游戏代际的原始枚举值"
                                )
                                .addIntegerProperty(
                                        "costMin",
                                        "最低能量费用，包含该值，必须非负"
                                )
                                .addIntegerProperty(
                                        "costMax",
                                        "最高能量费用，包含该值。查询固定费用时与costMin填写相同值"
                                )
                                .addIntegerProperty(
                                        "costCode",
                                        "特殊费用原始编码，仅允许-1或-2，不能与费用范围同时使用"
                                )
                                .addIntegerProperty(
                                        "starCost",
                                        "星星费用，与普通能量费用相互独立"
                                )
                                .addIntegerProperty(
                                        "limit",
                                        "每页返回数量，默认10，范围1至50"
                                )
                                .addIntegerProperty(
                                        "offset",
                                        "分页偏移量，默认0"
                                )
                                .required("gameCode", "locale")
                                .build()
                )
                .build();
    }

    private String optionalText(JsonNode args, String field) {
        JsonNode value = args.get(field);

        if (value == null || value.isNull()) {
            return null;
        }

        if (!value.isString()) {
            throw new IllegalArgumentException(
                    field + " 必须是字符串"
            );
        }

        return value.stringValue().strip();
    }

    private String requiredText(JsonNode args, String field) {
        String required = optionalText(args, field);
        if (required == null || required.isBlank()) {
            throw new IllegalArgumentException(field + " 为必填参数，不能为空");
        }
        return required;
    }

    private Integer optionalInt(JsonNode args, String field) {
        JsonNode value = args.get(field);

        if (value == null || value.isNull()) {
            return null;
        }

        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new IllegalArgumentException(
                    field + " 必须是有效整数"
            );
        }

        return value.intValue();
    }

    public String execute(String arguments) {
        if (arguments == null || arguments.isBlank()) {
            return invalid("参数必须是非空 JSON 对象");
        }
        JsonNode args;
        try {
            args = objectMapper.readTree(arguments);
        } catch (JacksonException e) {
            return invalid("JSON 格式错误");
        }
        if (args == null || !args.isObject()) {
            return invalid("参数必须是 JSON 对象");
        }

        String gameCode, locale;
        CardFilter filter;
        try {
            gameCode = requiredText(args, "gameCode");
            locale = requiredText(args, "locale");
            filter = parseFilter(args);
        } catch (IllegalArgumentException e) {
            return invalid(e.getMessage());
        }

        CardPage result;
        try {
            result = cardService.filterCards(gameCode, locale, filter);
        } catch (CardService.InvalidCardArgument e) {
            return invalid(e.getMessage());
        }
        return objectMapper.writeValueAsString(result);
    }

    private CardFilter parseFilter(JsonNode args) {
        return new CardFilter(
                optionalText(args, "color"),
                optionalText(args, "cardType"),
                optionalText(args, "rarity"),
                optionalText(args, "target"),
                optionalInt(args, "costMin"),
                optionalInt(args, "costMax"),
                optionalInt(args, "costCode"),
                optionalInt(args, "starCost"),
                optionalInt(args, "limit"),
                optionalInt(args, "offset")
        );

    }

    private String invalid(String message) {
        return objectMapper.writeValueAsString(Map.of("error", "INVALID_ARGUMENT", "message", message));
    }
}
