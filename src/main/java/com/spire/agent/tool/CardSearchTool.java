package com.spire.agent.tool;

import com.spire.agent.service.CardService;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Locale;
import java.util.Map;

@Component
public class CardSearchTool implements AgentTool{

    private final CardService cardService;
    private final ObjectMapper objectMapper;

    public CardSearchTool(CardService cardService,
                          ObjectMapper objectMapper) {
        this.cardService = cardService;
        this.objectMapper = objectMapper;
    }

    @Override
    public ToolSpecification specification() {

        return ToolSpecification.builder()
                .name("search_cards")
                .description("""
                仅按卡牌名称查候选，最多 10 条，精确名优先。已知原始 ID 时直接用 get_card。
                首选语言无匹配会自动尝试另一种语言。matchedLocale 为命中语言，exactName 表示全名匹配。
                多个同名候选要区分职业。不能按效果、费用或类型筛选。
                """)
                .parameters(
                        JsonObjectSchema.builder()
                                .addEnumProperty(
                                        "gameCode",
                                        List.of("STS1", "STS2"),
                                        "游戏版本"
                                )
                                .addEnumProperty(
                                        "locale",
                                        List.of("zh", "en"),
                                        "输入牌名的语言，与回答语言无关。英文名用 en，中文名用 zh"
                                )
                                .addStringProperty(
                                        "keyword",
                                        "原始牌名或名称片段，不含游戏名、费用或提问内容"
                                )
                                .required("gameCode", "locale", "keyword")
                                .build()
                )
                .build();
    }

    private String requireText(JsonNode args, String field) {

        JsonNode value = args.get(field);

        if (value == null || value.isNull()) {
            throw new IllegalArgumentException(
                    "缺少必填参数：" + field
            );
        }

        if (!value.isString()) {
            throw new IllegalArgumentException(
                    "参数必须是字符串：" + field
            );
        }

        String text = value.stringValue().strip();

        if (text.isEmpty()) {
            throw new IllegalArgumentException(
                    "参数不能为空：" + field
            );
        }

        return text;
    }

    public String execute(String arguments) {

        if (arguments == null || arguments.isBlank()) return invalid("参数必须是 JSON 对象");
        String gameCode, locale, keyword;
        try {
            JsonNode args = objectMapper.readTree(arguments);
            if (args == null || !args.isObject()) return invalid("参数必须是 JSON 对象");
            gameCode = requireText(args, "gameCode").toUpperCase(Locale.ROOT);
            locale = requireText(args, "locale").toLowerCase(Locale.ROOT);
            keyword = requireText(args, "keyword");
            if (keyword.indexOf(0) >= 0) return invalid("名称不能包含空字符");
        } catch (JacksonException e) {
            return invalid("JSON 格式错误");
        } catch (IllegalArgumentException e) {
            return invalid(e.getMessage());
        }

        // 只在 Agent 工具层回退，保留 HTTP 接口的单语言契约。
        try {
            var cards = cardService.searchByName(gameCode, locale, keyword);
            if (cards.isEmpty()) {
                locale = "zh".equals(locale) ? "en" : "zh";
                cards = cardService.searchByName(gameCode, locale, keyword);
            }
            var result = objectMapper.createArrayNode();
            for (var card : cards) {
                ObjectNode row = objectMapper.valueToTree(card);
                row.put("matchedLocale", locale);
                row.put("exactName", keyword.equalsIgnoreCase(card.name()));
                result.add(row);
            }
            return objectMapper.writeValueAsString(result);
        } catch (CardService.InvalidCardArgument e) {
            return invalid(e.getMessage());
        }
    }

    private String invalid(String message) {
        return objectMapper.writeValueAsString(Map.of("error", "INVALID_ARGUMENT", "message", message));
    }
}
