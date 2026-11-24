package com.shanyangcode.infinitechatagent.tools;

import com.shanyangcode.infinitechatagent.common.GroupJson;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.*;
import com.shanyangcode.infinitechatagent.repository.GroupRepository;
import com.shanyangcode.infinitechatagent.service.GroupFileService;
import com.shanyangcode.infinitechatagent.service.GroupService;
import dev.langchain4j.agent.tool.Tool;
import java.util.List;

/** 权限上下文由服务端绑定，模型不能通过参数选择其他群或用户。 */
public class GroupQueryTools {

    private final String groupId;
    private final String userId;
    private final long cutoff;
    private final GroupService groups;
    private final GroupRepository repository;
    private final GroupFileService files;
    private final List<Source> sources;

    public GroupQueryTools(
        String groupId,
        String userId,
        long cutoff,
        GroupService groups,
        GroupRepository repository,
        GroupFileService files,
        List<Source> sources
    ) {
        this.groupId = groupId;
        this.userId = userId;
        this.cutoff = cutoff;
        this.groups = groups;
        this.repository = repository;
        this.files = files;
        this.sources = sources;
    }

    @Tool("用简短关键词检索本群历史消息，返回时间、发言人、消息id和正文；只检索本次提问之前的消息。")
    public String searchGroupMessages(String keyword) {
        groups.requireMember(groupId, userId);
        String query = GroupService.text(keyword, "关键词", 100);
        List<Message> messages = repository.searchMessages(groupId, query, cutoff, 10);
        messages.forEach(message -> sources.add(messageSource(message)));
        return GroupJson.write(
            messages
                .stream()
                .map(message ->
                    java.util.Map.of(
                        "id",
                        message.getId(),
                        "senderName",
                        message.getSenderName(),
                        "createdAt",
                        message.getCreatedAt(),
                        "content",
                        message.getContent().substring(0, Math.min(1200, message.getContent().length()))
                    )
                )
                .toList()
        );
    }

    @Tool("按内容语义检索本群已成功入库且未删除的文件；返回文件id、名称、页码和原文片段。")
    public String searchGroupFiles(String query) {
        List<Source> found = files.search(groupId, userId, query);
        sources.addAll(found);
        return GroupJson.write(found);
    }

    public static Source messageSource(Message message) {
        Source source = new Source();
        source.setType("MESSAGE");
        source.setId(message.getId());
        source.setSeq(message.getSeq());
        source.setTitle(message.getSenderName() + " · " + message.getCreatedAt());
        source.setExcerpt(message.getContent().substring(0, Math.min(500, message.getContent().length())));
        return source;
    }
}
