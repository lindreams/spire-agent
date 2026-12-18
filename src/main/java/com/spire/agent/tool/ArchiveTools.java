package com.spire.agent.tool;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Configuration(proxyBeanMethods = false)
public class ArchiveTools {
    private final ObjectMapper mapper;
    private final Path data;
    private final Map<String, JsonNode> files = new ConcurrentHashMap<>();

    public ArchiveTools(ObjectMapper mapper, @Value("${spire.data-dir:${SPIRE_DATA_DIR:${spire.archive:../spire-archive}/data}}") String directory) {
        this.mapper = mapper;
        this.data = Path.of(directory);
    }

    @Bean AgentTool relics() { return new Lookup("relics", "遗物"); }
    @Bean AgentTool potions() { return new Lookup("potions", "药水"); }
    @Bean AgentTool monsters() { return new Lookup("monsters", "怪物及其血量、招式"); }
    @Bean AgentTool events() { return new Lookup("events", "事件及选项"); }
    @Bean AgentTool keywords() { return new Lookup("keywords", "关键词及定义"); }

    private JsonNode load(String file) {
        return files.computeIfAbsent(file, key -> mapper.readTree(data.resolve(key).toFile()));
    }

    private record Hit(JsonNode source, JsonNode zh, String matchedLocale, boolean exactName) {}

    private static int rank(JsonNode entry, String query) {
        int rank = 2;
        List<String> names = new ArrayList<>();
        names.add(entry.path("name").asString(""));
        entry.path("names").forEach(alias -> names.add(alias.asString("")));
        for (String name : names) {
            if (name.equalsIgnoreCase(query)) return 0;
            if (name.toLowerCase(Locale.ROOT).contains(query)) rank = 1;
        }
        return rank;
    }

    private class Lookup implements AgentTool {
        private final String category;
        private final ToolSpecification spec;

        Lookup(String category, String label) {
            this.category = category;
            spec = ToolSpecification.builder().name("search_" + category)
                    .description("按名称片段、别名或完整 ID 查询" + label + "，最多 5 条。source 为英文原始数据，zh 为可用的中文翻译。")
                    .parameters(JsonObjectSchema.builder()
                            .addEnumProperty("gameCode", List.of("STS1", "STS2"), "游戏版本")
                            .addEnumProperty("locale", List.of("zh", "en"), "优先匹配语言")
                            .addStringProperty("keyword", "名称或 ID")
                            .required("gameCode", "locale", "keyword").build()).build();
        }

        public ToolSpecification specification() { return spec; }

        public String execute(String arguments) {
            String invalid = "{\"error\":\"INVALID_ARGUMENT\",\"message\":\"需要 gameCode(STS1/STS2)、locale(zh/en) 和非空 keyword 字符串\"}";
            if (arguments == null) return invalid;
            String game, locale, query;
            try {
                JsonNode args = mapper.readTree(arguments);
                if (!args.path("gameCode").isString() || !args.path("locale").isString()
                        || !args.path("keyword").isString()) return invalid;
                game = args.get("gameCode").stringValue().strip().toLowerCase(Locale.ROOT);
                locale = args.get("locale").stringValue().strip().toLowerCase(Locale.ROOT);
                query = args.get("keyword").stringValue().strip().toLowerCase(Locale.ROOT);
                if (!Set.of("sts1","sts2").contains(game) || !Set.of("en","zh").contains(locale)
                        || query.isBlank() || query.indexOf(0) >= 0) return invalid;
            } catch (JacksonException e) {
                return invalid;
            }

            try {
                var entries = load(game + "/" + category + ".json");
                var translations = load(game + "/localization/zh.json").path(category);
                if (!entries.isArray() || !translations.isObject()) throw new IllegalStateException();
                List<Hit> hits = new ArrayList<>();
                for (var item : entries) {
                    String id = item.path("id").asString("");
                    var zh = translations.path(id);
                    int enRank = rank(item, query);
                    int zhRank = rank(zh, query);
                    boolean byId = id.equalsIgnoreCase(query);
                    if (!byId && Math.min(enRank, zhRank) == 2) continue;
                    String match = enRank == zhRank ? locale : enRank < zhRank ? "en" : "zh";
                    boolean exact = Math.min(enRank, zhRank) == 0;
                    hits.add(new Hit(item, zh.isMissingNode() ? null : zh, byId && !exact ? "id" : match, exact));
                }
                return mapper.writeValueAsString(hits.stream()
                        .sorted(Comparator.comparingInt((Hit h) -> h.exactName || h.matchedLocale.equals("id") ? 0 : 1)
                                .thenComparing(h -> !h.matchedLocale.equals(locale)))
                        .limit(5).toList());
            } catch (JacksonException | IllegalStateException e) {
                return "{\"error\":\"ARCHIVE_UNAVAILABLE\",\"message\":\"请检查 SPIRE_DATA_DIR 下的数据与中文翻译文件\"}";
            }
        }
    }
}
