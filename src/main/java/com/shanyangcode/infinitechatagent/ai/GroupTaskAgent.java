package com.shanyangcode.infinitechatagent.ai;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;

/** 私人摘要和提取任务不配置共享聊天记忆，也不注册写入或外部工具。 */
public interface GroupTaskAgent {
    @SystemMessage(fromResource = "system-prompt/group-task.txt")
    String execute(@UserMessage String context);
}
