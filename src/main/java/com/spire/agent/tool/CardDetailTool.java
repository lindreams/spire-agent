package com.spire.agent.tool;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.spire.agent.service.CardService;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class CardDetailTool implements AgentTool {
    private static final Logger log = LoggerFactory.getLogger(CardDetailTool.class);
    private final CardService cardService;
    private final ObjectMapper objectMapper;

    public CardDetailTool(CardService cardService,
                          ObjectMapper objectMapper) {
        this.cardService = cardService;
        this.objectMapper = objectMapper;
    }
    @Override
    public ToolSpecification specification() {

        return ToolSpecification.builder()
                .name("get_card")
                .description("""
                        已有明确的原始 ID 时直接按游戏和 ID 查详情，返回目标、关键词和升级数据。
                        只有牌名时先用 search_cards 确定 ID。found=false 表示该游戏下无此 ID。
                        """)
                .parameters(
                        JsonObjectSchema.builder()
                                .addEnumProperty(
                                        "gameCode",
                                        List.of("STS1", "STS2"),
                                        "游戏版本"
                                )
                                .addStringProperty(
                                        "externalId",
                                        "用户明确给出的卡牌 ID 或 search_cards 已确认的 externalId，保留原始大小写"
                                )
                                .addEnumProperty(
                                        "locale",
                                        List.of("zh", "en"),
                                        "返回语言"
                                )
                                .required(
                                        "gameCode",
                                        "externalId",
                                        "locale"
                                )
                                .build()
                )
                .build();
    }

    public String execute(String arguments) {

        try {
            return query(arguments);
        } catch (RuntimeException e) {
            log.error("get_card execution failed", e);
            throw e;
        }
    }

    private String query(String arguments) {
        if (arguments == null || arguments.isBlank()) {
            return invalid("参数必须是 JSON 对象");
        }
        JsonNode args;
        try {
            args = objectMapper.readTree(arguments);
        } catch (JacksonException e) {
            return invalid("JSON 格式错误");
        }
        if (!args.isObject()) {
            return invalid("参数必须是 JSON 对象");
        }
        for (String field : List.of("gameCode", "externalId", "locale")) {
            if (!args.path(field).isString()) {
                return invalid(field + " 为必填字符串");
            }
        }

        try {
            var card = cardService.getCard(args.get("gameCode").stringValue(),
                    args.get("externalId").stringValue(), args.get("locale").stringValue());
            return card.isPresent()
                    ? objectMapper.writeValueAsString(Map.of("found", true, "card", card.get()))
                    : objectMapper.writeValueAsString(Map.of("found", false, "message", "未找到指定卡牌"));
        } catch (CardService.InvalidCardArgument e) {
            return invalid(e.getMessage());
        }
    }

    private String invalid(String message) {
        return objectMapper.writeValueAsString(Map.of("error", "INVALID_ARGUMENT", "message", message));
    }
}
