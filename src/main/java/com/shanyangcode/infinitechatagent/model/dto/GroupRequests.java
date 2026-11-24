package com.shanyangcode.infinitechatagent.model.dto;

import com.shanyangcode.infinitechatagent.model.group.GroupModels.TodoDraft;
import java.util.List;
import lombok.Data;

public final class GroupRequests {

    private GroupRequests() {}

    @Data
    public static class Auth {

        private String username;
        private String password;
        private String displayName;
    }

    @Data
    public static class Create {

        private String name;
    }

    @Data
    public static class Join {

        private String inviteCode;
    }

    @Data
    public static class Update {

        private String name;
        private String announcement;
        private Boolean botEnabled;
    }

    @Data
    public static class TransferOwner {

        private String userId;
    }

    @Data
    public static class SendMessage {

        private String content;
        private String clientRequestId;
        private boolean mentionsBot;
    }

    @Data
    public static class Read {

        private long seq;
    }

    @Data
    public static class AiRange {

        private Long fromSeq;
        private Long toSeq;
    }

    @Data
    public static class ConfirmTodos {

        private String taskId;
        private List<TodoDraft> drafts;
    }

    @Data
    public static class UpdateTodo {

        private String title;
        private String assigneeId;
        private String dueAt;
        private String status;
    }
}
