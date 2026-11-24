package com.shanyangcode.infinitechatagent.monitor;

import com.shanyangcode.infinitechatagent.model.group.GroupModels.AiTask;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;

/** 每次模型调用显式绑定任务上下文，避免异步工具回调复用线程中的旧身份。 */
public final class GroupModelContext {

    private final MonitorContext context;

    public GroupModelContext(AiTask task) {
        context = MonitorContext.builder()
            .groupId(task.getGroupId())
            .groupUserId(task.getUserId())
            .groupTaskId(task.getId())
            .build();
    }

    public ChatModel wrap(ChatModel delegate) {
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                MonitorContext previous = MonitorContextHolder.getContext();
                MonitorContextHolder.setContext(context);
                try {
                    return delegate.chat(request);
                } finally {
                    restore(previous);
                }
            }

            @Override
            public ChatRequestParameters defaultRequestParameters() {
                return delegate.defaultRequestParameters();
            }
        };
    }

    public StreamingChatModel wrap(StreamingChatModel delegate) {
        return new StreamingChatModel() {
            @Override
            public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
                MonitorContext previous = MonitorContextHolder.getContext();
                MonitorContextHolder.setContext(context);
                try {
                    delegate.chat(request, handler);
                } finally {
                    restore(previous);
                }
            }

            @Override
            public ChatRequestParameters defaultRequestParameters() {
                return delegate.defaultRequestParameters();
            }
        };
    }

    private static void restore(MonitorContext previous) {
        if (previous == null) MonitorContextHolder.clearContext();
        else MonitorContextHolder.setContext(previous);
    }
}
