package com.shanyangcode.infinitechatagent.model.group;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import lombok.Data;

/** 群组业务模型。敏感存储字段不参与接口序列化。 */
public final class GroupModels {

    private GroupModels() {}

    @Data
    public static class User {

        private String id;
        private String username;
        private String displayName;

        @JsonIgnore
        private String passwordHash;

        private Instant createdAt;
    }

    @Data
    public static class ChatGroup {

        private String id;
        private String name;
        private String announcement;
        private String ownerId;
        private String inviteCode;
        private boolean botEnabled;
        private long nextSeq;
        private long lastReadSeq;
        private long unreadCount;
        private String role;
        private Instant createdAt;
    }

    @Data
    public static class Member {

        private String userId;
        private String displayName;
        private String username;
        private String role;
        private Instant joinedAt;
    }

    @Data
    public static class Source {

        private String type;
        private String id;
        private String title;
        private String excerpt;
        private Long seq;
        private Integer page;
        private Integer version;
        private Integer lineStart;
        private Integer lineEnd;
    }

    @Data
    public static class Message {

        private String id;
        private String groupId;
        private long seq;
        private String senderId;
        private String senderName;
        private String senderType;
        private String content;
        private String clientRequestId;
        private boolean mentionsBot;
        private List<Source> sources = new ArrayList<>();
        private Instant createdAt;
    }

    @Data
    public static class SendResult {

        private Message message;
        private AiTask task;
    }

    @Data
    public static class AiTask {

        private String id;
        private String groupId;
        private String userId;
        private String taskType;
        private String status;
        private String sourceMessageId;
        private long fromSeq;
        private long toSeq;
        private String result;
        private String errorMessage;
        private Instant createdAt;
        private Instant updatedAt;
    }

    @Data
    public static class Todo {

        private String id;
        private String groupId;
        private String title;
        private String assigneeId;
        private Instant dueAt;
        private String status;
        private String createdBy;
        private List<String> sourceMessageIds = new ArrayList<>();
        private String sourceDraftId;

        @JsonIgnore
        private String fingerprint;

        private Instant createdAt;
        private Instant updatedAt;
    }

    @Data
    public static class GroupFile {

        private String id;
        private String groupId;
        private String uploadedBy;
        private String name;

        @JsonIgnore
        private String storageName;

        private String contentType;
        private long sizeBytes;
        private int version;
        private String status;
        private String errorMessage;
        private Instant createdAt;
        private Instant deletedAt;
    }

    @Data
    public static class TodoDraft {

        private String draftId;
        private String title;
        private String assigneeId;
        private String assigneeName;
        private String dueAt;
        private List<String> sourceMessageIds = new ArrayList<>();
        private String existingTodoId;
    }
}
