package com.spire.agent.tool;

import com.spire.agent.service.CardService;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

@Component
public class CardSearchTool {

    private final CardService cardService;
    private final ObjectMapper objectMapper;

    public CardSearchTool(CardService cardService,
                          ObjectMapper objectMapper) {
        this.cardService = cardService;
        this.objectMapper = objectMapper;
    }

    public static ToolSpecification specification() {

        return ToolSpecification.builder()
                .name("search_cards")
                .description("""
                根据卡牌名称或关键词搜索《杀戮尖塔》卡牌。
                当用户询问某张卡牌的费用、伤害、格挡或效果时使用。
                支持《杀戮尖塔1》和《杀戮尖塔2》，支持中文和英文查询。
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
                                        "查询语言"
                                )
                                .addStringProperty(
                                        "keyword",
                                        "卡牌名称或搜索关键词"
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

        if (!value.isTextual()) {
            throw new IllegalArgumentException(
                    "参数必须是字符串：" + field
            );
        }

        String text = value.asText().trim();

        if (text.isEmpty()) {
            throw new IllegalArgumentException(
                    "参数不能为空：" + field
            );
        }

        return text;
    }

    public String execute(String arguments) {

        JsonNode args = objectMapper.readTree(arguments);

        String gameCode = args.path("gameCode").asText();
        String locale = args.path("locale").asText();
        String keyword = args.path("keyword").asText();

        var cards = cardService.searchByName(
                gameCode, locale, keyword
        );

        return objectMapper.writeValueAsString(cards);
    }
}