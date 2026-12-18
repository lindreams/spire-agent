package com.spire.agent;

import com.spire.agent.model.CardPage;
import com.spire.agent.repository.CardRepository;
import com.spire.agent.service.CardService;
import com.spire.agent.tool.CardFilterTool;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CardFilterToolTests {
    private final ObjectMapper json = new ObjectMapper();
    private final CardRepository repo = mock(CardRepository.class);
    private final CardFilterTool tool = new CardFilterTool(new CardService(repo), json);
    private static final String INPUT = """
            {"gameCode":"STS1","locale":"zh","costMin":0}
            """;

    private void invalid(String input) {
        var response = json.readTree(tool.execute(input));
        assertThat(response.get("error").stringValue()).isEqualTo("INVALID_ARGUMENT");
        assertThat(response.get("message").stringValue()).isNotBlank();
        verifyNoInteractions(repo);
    }

    @Test void rejectsInvalidJsonAndNonObjects() {
        invalid(null);
        for (String input : List.of(" ", "{", "null", "[]", "123")) invalid(input);
    }

    @Test void identifiesMissingFieldsAndInvalidIntegers() {
        invalid("{}");
        assertThat(tool.execute("{}")).contains("gameCode");
        for (String value : List.of("0.5", "2147483648", "true", "[]")) {
            invalid(INPUT.replace(":0", ":" + value));
        }
    }

    @Test void returnsServiceValidationErrorsWithoutQuerying() {
        invalid(INPUT.replace("STS1", "STS3"));
        invalid(INPUT.replace(":0", ":-1"));
    }

    @Test void returnsStructuredPageAndPreservesZeroAndNull() {
        when(repo.filterCards(eq("STS1"), eq("zh"), any())).thenAnswer(call -> {
            com.spire.agent.model.CardFilter filter = call.getArgument(2);
            assertThat(filter.costMin()).isZero();
            assertThat(filter.costMax()).isNull();
            return new CardPage("STS1", "zh", 0, 10, 0, false, List.of());
        });
        var result = json.readTree(tool.execute(INPUT));
        assertThat(result.get("total").intValue()).isZero();
        assertThat(result.get("items").isArray()).isTrue();
        assertThat(result.has("error")).isFalse();
    }

    @Test void doesNotReportInternalFailuresAsInvalidInput() {
        when(repo.filterCards(any(), any(), any())).thenThrow(new IllegalArgumentException("internal"));
        assertThatThrownBy(() -> tool.execute(INPUT)).hasMessage("internal");
    }
}
