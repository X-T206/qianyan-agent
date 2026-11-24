package com.shanyangcode.infinitechatagent.tools;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.service.tool.ToolExecutor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class McpSearchToolExecutorTest {

    private static final ToolExecutionRequest REQUEST = ToolExecutionRequest.builder()
            .id("search-1").name("webSearchPro").arguments("{\"search_query\":\"温州市瓯海区天气\"}").build();

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "[]", "null", "\"[]\"", "\"\"", "\"null\""})
    void emptySearchResultsTellTheModelToRetryInsteadOfGuessingANetworkFailure(String result) {
        var executor = new McpSearchToolExecutor((request, id) -> result);

        assertThat(executor.execute(REQUEST, 1L))
                .contains("\"status\":\"empty\"", "更换搜索引擎", "不能据此判断网络故障");
    }

    @Test
    void decodesBigModelDoubleEncodedJsonWithoutLosingDatesOrUnicode() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        String result = "[{\"title\":\"瓯海天气预报\",\"publish_date\":\"2026-11-23\",\"content\":\"24日多云，14～18℃\"}]";
        String encoded = json.writeValueAsString(json.writeValueAsString(result));

        assertThat(new McpSearchToolExecutor((request, id) -> encoded).execute(REQUEST, 1L))
                .isEqualTo(result);
    }

    @ParameterizedTest
    @ValueSource(strings = {"工具调用超时", "{\"error\":\"服务不可用\"}", "not JSON", "[incomplete"})
    void preservesUpstreamErrorsAndNonJsonMessages(String result) {
        assertThat(new McpSearchToolExecutor((request, id) -> result).execute(REQUEST, 1L))
                .isEqualTo(result);
    }

    @Test
    void forwardsRequestAndMemoryIdWithoutChangingArguments() {
        ToolExecutor delegate = mock(ToolExecutor.class);
        when(delegate.execute(REQUEST, 17L)).thenReturn("[{\"title\":\"forecast\"}]");

        new McpSearchToolExecutor(delegate).execute(REQUEST, 17L);

        verify(delegate).execute(REQUEST, 17L);
        verifyNoMoreInteractions(delegate);
    }

    @Test
    void propagatesToolFailuresInsteadOfDisguisingThemAsMissingWeather() {
        var failure = new IllegalStateException("upstream unavailable");
        var executor = new McpSearchToolExecutor((request, id) -> { throw failure; });

        assertThatThrownBy(() -> executor.execute(REQUEST, 1L)).isSameAs(failure);
    }
}
