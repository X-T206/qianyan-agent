package com.shanyangcode.infinitechatagent.config;

import com.alibaba.dashscope.aigc.generation.GenerationParam;
import com.shanyangcode.infinitechatagent.monitor.AiModelMonitorListener;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.community.model.dashscope.QwenChatModel;
import dev.langchain4j.community.model.dashscope.QwenStreamingChatModel;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class DashScopeToolMessagesTest {

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void synchronousModelSendsEveryToolResultToDashScope(boolean timeFirst) {
        var model = (QwenChatModel) config().chatModel();
        var captured = new AtomicReference<GenerationParam>();
        model.setGenerationParamCustomizer(builder -> {
            captured.set(builder.build());
            throw new StopBeforeNetwork();
        });

        try {
            model.chat(multiToolRequest(timeFirst));
        } catch (StopBeforeNetwork expected) {
            // Inspect the actual DashScope payload without sending an HTTP request.
        }

        assertBothResultsSurvive(captured.get());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void streamingModelSendsEveryToolResultToDashScope(boolean timeFirst) {
        var model = (QwenStreamingChatModel) config().streamingChatModel();
        var captured = new AtomicReference<GenerationParam>();
        model.setGenerationParamCustomizer(builder -> {
            captured.set(builder.build());
            throw new StopBeforeNetwork();
        });

        try {
            model.chat(multiToolRequest(timeFirst), new StreamingChatResponseHandler() {
                @Override
                public void onPartialResponse(String text) { }

                @Override
                public void onCompleteResponse(ChatResponse response) { }

                @Override
                public void onError(Throwable error) {
                    if (!(error instanceof StopBeforeNetwork)) {
                        throw new AssertionError(error);
                    }
                }
            });
        } catch (StopBeforeNetwork expected) {
            // The customizer aborts after constructing the actual provider payload.
        }

        assertBothResultsSurvive(captured.get());
    }

    private static DashScopeModelConfig config() {
        var config = new DashScopeModelConfig();
        ReflectionTestUtils.setField(config, "apiKey", "test-key-never-sent");
        ReflectionTestUtils.setField(config, "modelName", "qwen-max");
        ReflectionTestUtils.setField(config, "aiModelMonitorListener", mock(AiModelMonitorListener.class));
        return config;
    }

    private static ChatRequest multiToolRequest(boolean timeFirst) {
        var timeCall = ToolExecutionRequest.builder()
                .id("time-1").name("getCurrentTimeInShanghai").arguments("{}").build();
        var searchCall = ToolExecutionRequest.builder()
                .id("search-1").name("webSearchPro").arguments("{}").build();
        return ChatRequest.builder().messages(
                SystemMessage.from("Use the tool results to answer the weather question."),
                UserMessage.from("查询当前温州瓯海天气"),
                timeFirst ? AiMessage.from(timeCall, searchCall) : AiMessage.from(searchCall, timeCall),
                timeFirst ? ToolExecutionResultMessage.from(timeCall, "2026-11-24 08:00:00 中国标准时间")
                        : ToolExecutionResultMessage.from(searchCall, "2026-11-24 温州市瓯海区天气预报"),
                timeFirst ? ToolExecutionResultMessage.from(searchCall, "2026-11-24 温州市瓯海区天气预报")
                        : ToolExecutionResultMessage.from(timeCall, "2026-11-24 08:00:00 中国标准时间"))
                .build();
    }

    private static void assertBothResultsSurvive(GenerationParam payload) {
        assertThat(payload).isNotNull();
        var results = payload.getMessages().stream().filter(message -> "tool".equals(message.getRole())).toList();
        assertThat(results).hasSize(2);
        assertThat(results).extracting(message -> message.getToolCallId()).containsExactlyInAnyOrder("time-1", "search-1");
        assertThat(results).extracting(message -> message.getContent())
                .containsExactlyInAnyOrder("2026-11-24 08:00:00 中国标准时间", "2026-11-24 温州市瓯海区天气预报");
    }

    private static class StopBeforeNetwork extends RuntimeException { }
}
