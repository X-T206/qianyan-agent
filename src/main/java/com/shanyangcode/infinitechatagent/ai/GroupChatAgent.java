package com.shanyangcode.infinitechatagent.ai;

import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import reactor.core.publisher.Flux;

public interface GroupChatAgent {
    @SystemMessage(fromResource = "system-prompt/group-agent.txt")
    Flux<String> chat(@MemoryId String conversationId, @UserMessage String context);
}
