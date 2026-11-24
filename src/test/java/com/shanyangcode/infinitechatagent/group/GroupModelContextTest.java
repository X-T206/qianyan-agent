package com.shanyangcode.infinitechatagent.group;

import static org.assertj.core.api.Assertions.*;

import com.shanyangcode.infinitechatagent.monitor.*;
import com.shanyangcode.infinitechatagent.service.GroupService;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class GroupModelContextTest {

    @AfterEach
    void clear() {
        MonitorContextHolder.clearContext();
    }

    @Test
    void bindsTheCorrectGroupForSynchronousCallsAndRestoresThePreviousContext() {
        var old = MonitorContext.builder().sessionId(42L).userId(17L).build();
        MonitorContextHolder.setContext(old);
        ChatModel delegate = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                assertThat(MonitorContextHolder.getContext().getGroupId()).isEqualTo("group-one");
                assertThat(MonitorContextHolder.getContext().getGroupUserId()).isEqualTo("user-one");
                return ChatResponse.builder().aiMessage(AiMessage.from("ok")).build();
            }
        };
        var wrapper = new GroupModelContext(GroupService.task("group-one", "user-one", "BOT", 0, 1)).wrap(delegate);
        wrapper.chat(ChatRequest.builder().messages(UserMessage.from("hello")).build());
        assertThat(MonitorContextHolder.getContext()).isSameAs(old);
    }

    @Test
    void bindsStreamingToolContinuationRequestsAndClearsContextAfterFailure() {
        StreamingChatModel delegate = new StreamingChatModel() {
            @Override
            public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
                assertThat(MonitorContextHolder.getContext().getGroupId()).isEqualTo("group-two");
                throw new IllegalStateException("test-error");
            }
        };
        var wrapper = new GroupModelContext(GroupService.task("group-two", "user-two", "BOT", 0, 1)).wrap(delegate);
        assertThatThrownBy(() ->
            wrapper.chat(
                ChatRequest.builder().messages(UserMessage.from("hello")).build(),
                new StreamingChatResponseHandler() {
                    public void onPartialResponse(String value) {}

                    public void onCompleteResponse(ChatResponse response) {}

                    public void onError(Throwable error) {}
                }
            )
        ).isInstanceOf(IllegalStateException.class);
        assertThat(MonitorContextHolder.getContext()).isNull();
    }
}
