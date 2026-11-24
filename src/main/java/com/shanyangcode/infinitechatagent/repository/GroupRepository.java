package com.shanyangcode.infinitechatagent.repository;

import com.shanyangcode.infinitechatagent.common.GroupJson;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.*;
import jakarta.annotation.Resource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class GroupRepository {

    @Resource(name = "groupJdbcTemplate")
    private JdbcTemplate jdbc;

    private static Timestamp ts(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    private static Instant instant(ResultSet rs, String name) throws SQLException {
        Timestamp value = rs.getTimestamp(name);
        return value == null ? null : value.toInstant();
    }

    private <T> T first(String sql, RowMapper<T> mapper, Object... args) {
        List<T> result = jdbc.query(sql, mapper, args);
        return result.isEmpty() ? null : result.get(0);
    }

    public void insertUser(User user) {
        jdbc.update(
            "INSERT INTO ic_group_user(id,username,display_name,password_hash,created_at) VALUES(?,?,?,?,?)",
            user.getId(),
            user.getUsername(),
            user.getDisplayName(),
            user.getPasswordHash(),
            ts(user.getCreatedAt())
        );
    }

    public User user(String id) {
        return first("SELECT * FROM ic_group_user WHERE id=?", USER, id);
    }

    public User userByUsername(String username) {
        return first("SELECT * FROM ic_group_user WHERE username=?", USER, username);
    }

    public void insertGroup(ChatGroup group) {
        jdbc.update(
            "INSERT INTO ic_chat_group(id,name,announcement,owner_id,invite_code,bot_enabled,next_seq,created_at) VALUES(?,?,?,?,?,?,?,?)",
            group.getId(),
            group.getName(),
            group.getAnnouncement(),
            group.getOwnerId(),
            group.getInviteCode(),
            group.isBotEnabled(),
            group.getNextSeq(),
            ts(group.getCreatedAt())
        );
    }

    public ChatGroup group(String id) {
        return first(
            "SELECT g.*, '' AS role, 0 AS last_read_seq, 0 AS unread_count FROM ic_chat_group g WHERE g.id=?",
            GROUP,
            id
        );
    }

    public ChatGroup groupByInvite(String code) {
        return first(
            "SELECT g.*, '' AS role, 0 AS last_read_seq, 0 AS unread_count FROM ic_chat_group g WHERE g.invite_code=?",
            GROUP,
            code
        );
    }

    public ChatGroup groupForUser(String groupId, String userId) {
        return first(groupSelect() + " WHERE g.id=? AND m.user_id=?", GROUP, groupId, userId);
    }

    public List<ChatGroup> groups(String userId) {
        return jdbc.query(groupSelect() + " WHERE m.user_id=? ORDER BY g.created_at DESC", GROUP, userId);
    }

    private static String groupSelect() {
        return (
            "SELECT g.*,m.role,m.last_read_seq,(SELECT COUNT(*) FROM ic_group_message x " +
            "WHERE x.group_id=g.id AND x.seq>m.last_read_seq AND (x.sender_id IS NULL OR x.sender_id<>m.user_id)) AS unread_count " +
            "FROM ic_chat_group g JOIN ic_group_member m ON g.id=m.group_id"
        );
    }

    public void addMember(String groupId, String userId, String role, long readSeq) {
        jdbc.update(
            "INSERT INTO ic_group_member(group_id,user_id,role,last_read_seq,joined_at) VALUES(?,?,?,?,?)",
            groupId,
            userId,
            role,
            readSeq,
            ts(Instant.now())
        );
    }

    public List<Member> members(String groupId) {
        return jdbc.query(
            "SELECT m.*,u.display_name,u.username FROM ic_group_member m JOIN ic_group_user u ON m.user_id=u.id WHERE m.group_id=? ORDER BY m.joined_at",
            MEMBER,
            groupId
        );
    }

    public void removeMember(String groupId, String userId) {
        jdbc.update("DELETE FROM ic_group_member WHERE group_id=? AND user_id=?", groupId, userId);
    }

    public void updateGroup(ChatGroup group) {
        jdbc.update(
            "UPDATE ic_chat_group SET name=?,announcement=?,bot_enabled=? WHERE id=?",
            group.getName(),
            group.getAnnouncement(),
            group.isBotEnabled(),
            group.getId()
        );
    }

    public void updateInvite(String groupId, String code) {
        jdbc.update("UPDATE ic_chat_group SET invite_code=? WHERE id=?", code, groupId);
    }

    public void transferOwner(String groupId, String oldOwner, String newOwner) {
        jdbc.update("UPDATE ic_chat_group SET owner_id=? WHERE id=?", newOwner, groupId);
        jdbc.update("UPDATE ic_group_member SET role='MEMBER' WHERE group_id=? AND user_id=?", groupId, oldOwner);
        jdbc.update("UPDATE ic_group_member SET role='OWNER' WHERE group_id=? AND user_id=?", groupId, newOwner);
    }

    /** 调用方必须在事务内持有群行锁；所有序号分配共享该锁。 */
    public long lockGroup(String groupId) {
        Long seq = jdbc.queryForObject("SELECT next_seq FROM ic_chat_group WHERE id=? FOR UPDATE", Long.class, groupId);
        return seq == null ? 0 : seq;
    }

    public void updateSequence(String groupId, long seq) {
        jdbc.update("UPDATE ic_chat_group SET next_seq=? WHERE id=?", seq, groupId);
    }

    public void markRead(String groupId, String userId, long seq) {
        jdbc.update(
            "UPDATE ic_group_member SET last_read_seq=CASE WHEN last_read_seq<? THEN ? ELSE last_read_seq END WHERE group_id=? AND user_id=?",
            seq,
            seq,
            groupId,
            userId
        );
    }

    public Message message(String groupId, String id) {
        return first("SELECT * FROM ic_group_message WHERE group_id=? AND id=?", MESSAGE, groupId, id);
    }

    public Message messageByRequest(String groupId, String userId, String requestId) {
        return first(
            "SELECT * FROM ic_group_message WHERE group_id=? AND sender_id=? AND client_request_id=?",
            MESSAGE,
            groupId,
            userId,
            requestId
        );
    }

    public Message botMessage(String groupId, String taskId) {
        return first(
            "SELECT * FROM ic_group_message WHERE group_id=? AND sender_type='BOT' AND client_request_id=?",
            MESSAGE,
            groupId,
            taskId
        );
    }

    public void insertMessage(Message message) {
        jdbc.update(
            "INSERT INTO ic_group_message(id,group_id,seq,sender_id,sender_name,sender_type,content,client_request_id,mentions_bot,sources,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
            message.getId(),
            message.getGroupId(),
            message.getSeq(),
            message.getSenderId(),
            message.getSenderName(),
            message.getSenderType(),
            message.getContent(),
            message.getClientRequestId(),
            message.isMentionsBot(),
            GroupJson.write(message.getSources()),
            ts(message.getCreatedAt())
        );
    }

    public List<Message> messagesAfter(String groupId, long seq, int limit) {
        return jdbc.query(
            "SELECT * FROM ic_group_message WHERE group_id=? AND seq>? ORDER BY seq LIMIT ?",
            MESSAGE,
            groupId,
            seq,
            limit
        );
    }

    public List<Message> messagesBefore(String groupId, long seq, int limit) {
        List<Message> result = jdbc.query(
            "SELECT * FROM ic_group_message WHERE group_id=? AND seq<? ORDER BY seq DESC LIMIT ?",
            MESSAGE,
            groupId,
            seq,
            limit
        );
        Collections.reverse(result);
        return result;
    }

    public List<Message> messagesBetween(String groupId, long from, long to, int limit) {
        return jdbc.query(
            "SELECT * FROM ic_group_message WHERE group_id=? AND seq>? AND seq<=? ORDER BY seq LIMIT ?",
            MESSAGE,
            groupId,
            from,
            to,
            limit
        );
    }

    public List<Message> searchMessages(String groupId, String keyword, long toSeq, int limit) {
        return jdbc.query(
            "SELECT * FROM ic_group_message WHERE group_id=? AND seq<=? AND sender_type='USER' AND POSITION(LOWER(?) IN LOWER(content))>0 ORDER BY seq DESC LIMIT ?",
            MESSAGE,
            groupId,
            toSeq,
            keyword,
            limit
        );
    }

    public void insertTask(AiTask task) {
        jdbc.update(
            "INSERT INTO ic_group_ai_task(id,group_id,user_id,task_type,status,source_message_id,from_seq,to_seq,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
            task.getId(),
            task.getGroupId(),
            task.getUserId(),
            task.getTaskType(),
            task.getStatus(),
            task.getSourceMessageId(),
            task.getFromSeq(),
            task.getToSeq(),
            ts(task.getCreatedAt()),
            ts(task.getUpdatedAt())
        );
    }

    public AiTask task(String id) {
        return first("SELECT * FROM ic_group_ai_task WHERE id=?", TASK, id);
    }

    public List<AiTask> visibleTasks(String groupId, String userId) {
        return jdbc.query(
            "SELECT * FROM ic_group_ai_task WHERE group_id=? AND (task_type='BOT' OR user_id=?) ORDER BY created_at DESC LIMIT 20",
            TASK,
            groupId,
            userId
        );
    }

    public AiTask taskForMessage(String messageId) {
        return first("SELECT * FROM ic_group_ai_task WHERE source_message_id=?", TASK, messageId);
    }

    public AiTask taskForRange(String groupId, String userId, String type, long from, long to) {
        return first(
            "SELECT * FROM ic_group_ai_task WHERE group_id=? AND user_id=? AND task_type=? AND from_seq=? AND to_seq=? AND status<>'FAILED' ORDER BY created_at DESC LIMIT 1",
            TASK,
            groupId,
            userId,
            type,
            from,
            to
        );
    }

    public boolean startTask(String id) {
        return (
            jdbc.update(
                "UPDATE ic_group_ai_task SET status='RUNNING',updated_at=? WHERE id=? AND status='QUEUED'",
                ts(Instant.now()),
                id
            ) ==
            1
        );
    }

    public void finishTask(String id, String status, String result, String error) {
        jdbc.update(
            "UPDATE ic_group_ai_task SET status=?,result=?,error_message=?,updated_at=? WHERE id=?",
            status,
            result,
            error,
            ts(Instant.now()),
            id
        );
    }

    public void recoverTasks() {
        jdbc.update(
            "UPDATE ic_group_ai_task SET status='FAILED',error_message='服务已重启，请重新发起任务',updated_at=? WHERE status IN ('QUEUED','RUNNING')",
            ts(Instant.now())
        );
    }

    public void retryTask(String id) {
        jdbc.update(
            "UPDATE ic_group_ai_task SET status='QUEUED',error_message=NULL,result=NULL,updated_at=? WHERE id=? AND status='FAILED'",
            ts(Instant.now()),
            id
        );
    }

    public List<Todo> todos(String groupId) {
        return jdbc.query(
            "SELECT * FROM ic_group_todo WHERE group_id=? ORDER BY created_at DESC LIMIT 500",
            TODO,
            groupId
        );
    }

    public Todo todo(String groupId, String id) {
        return first("SELECT * FROM ic_group_todo WHERE group_id=? AND id=?", TODO, groupId, id);
    }

    public Todo todoByDraft(String groupId, String draftId) {
        return first("SELECT * FROM ic_group_todo WHERE group_id=? AND source_draft_id=?", TODO, groupId, draftId);
    }

    public Todo todoByFingerprint(String groupId, String fingerprint) {
        return first("SELECT * FROM ic_group_todo WHERE group_id=? AND fingerprint=?", TODO, groupId, fingerprint);
    }

    public void insertTodo(Todo todo) {
        jdbc.update(
            "INSERT INTO ic_group_todo(id,group_id,title,assignee_id,due_at,status,created_by,source_message_ids,source_draft_id,fingerprint,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
            todo.getId(),
            todo.getGroupId(),
            todo.getTitle(),
            todo.getAssigneeId(),
            ts(todo.getDueAt()),
            todo.getStatus(),
            todo.getCreatedBy(),
            GroupJson.write(todo.getSourceMessageIds()),
            todo.getSourceDraftId(),
            todo.getFingerprint(),
            ts(todo.getCreatedAt()),
            ts(todo.getUpdatedAt())
        );
    }

    public void updateTodo(Todo todo) {
        jdbc.update(
            "UPDATE ic_group_todo SET title=?,assignee_id=?,due_at=?,status=?,updated_at=? WHERE group_id=? AND id=?",
            todo.getTitle(),
            todo.getAssigneeId(),
            ts(todo.getDueAt()),
            todo.getStatus(),
            ts(Instant.now()),
            todo.getGroupId(),
            todo.getId()
        );
    }

    public void insertFile(GroupFile file) {
        jdbc.update(
            "INSERT INTO ic_group_file(id,group_id,uploaded_by,name,storage_name,content_type,size_bytes,version,status,created_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
            file.getId(),
            file.getGroupId(),
            file.getUploadedBy(),
            file.getName(),
            file.getStorageName(),
            file.getContentType(),
            file.getSizeBytes(),
            file.getVersion(),
            file.getStatus(),
            ts(file.getCreatedAt())
        );
    }

    public GroupFile file(String groupId, String id) {
        return first("SELECT * FROM ic_group_file WHERE group_id=? AND id=? AND deleted_at IS NULL", FILE, groupId, id);
    }

    public List<GroupFile> files(String groupId) {
        return jdbc.query(
            "SELECT * FROM ic_group_file WHERE group_id=? AND deleted_at IS NULL ORDER BY created_at DESC LIMIT 500",
            FILE,
            groupId
        );
    }

    public void fileStatus(String groupId, String id, String status, String error) {
        jdbc.update(
            "UPDATE ic_group_file SET status=?,error_message=? WHERE group_id=? AND id=? AND deleted_at IS NULL",
            status,
            error,
            groupId,
            id
        );
    }

    public boolean claimFile(String groupId, String id) {
        return (
            jdbc.update(
                "UPDATE ic_group_file SET status='PROCESSING',error_message=NULL WHERE group_id=? AND id=? AND deleted_at IS NULL AND status='QUEUED'",
                groupId,
                id
            ) ==
            1
        );
    }

    public boolean retryFile(String groupId, String id) {
        return (
            jdbc.update(
                "UPDATE ic_group_file SET status='QUEUED',error_message=NULL WHERE group_id=? AND id=? AND deleted_at IS NULL AND status='FAILED'",
                groupId,
                id
            ) ==
            1
        );
    }

    public boolean replaceFile(GroupFile file, int oldVersion) {
        return (
            jdbc.update(
                "UPDATE ic_group_file SET name=?,storage_name=?,content_type=?,size_bytes=?,version=?,status='QUEUED',error_message=NULL WHERE group_id=? AND id=? AND version=? AND deleted_at IS NULL AND status IN ('READY','FAILED')",
                file.getName(),
                file.getStorageName(),
                file.getContentType(),
                file.getSizeBytes(),
                file.getVersion(),
                file.getGroupId(),
                file.getId(),
                oldVersion
            ) ==
            1
        );
    }

    public void deleteFile(String groupId, String id) {
        jdbc.update(
            "UPDATE ic_group_file SET deleted_at=?,status='DELETED' WHERE group_id=? AND id=? AND deleted_at IS NULL",
            ts(Instant.now()),
            groupId,
            id
        );
    }

    public List<GroupFile> interruptedFiles() {
        return jdbc.query("SELECT * FROM ic_group_file WHERE status IN ('QUEUED','PROCESSING','DELETED')", FILE);
    }

    public String ragDocumentHash(String key) {
        return first(
            "SELECT content_hash FROM ic_rag_document_version WHERE document_key=?",
            (rs, row) -> rs.getString(1),
            key
        );
    }

    public void recordRagDocument(String key, String hash) {
        jdbc.update(
            "INSERT INTO ic_rag_document_version(document_key,content_hash,updated_at) VALUES(?,?,?) ON CONFLICT(document_key) DO UPDATE SET content_hash=EXCLUDED.content_hash,updated_at=EXCLUDED.updated_at",
            key,
            hash,
            ts(Instant.now())
        );
    }

    private static final RowMapper<User> USER = (r, n) -> {
        User user = new User();
        user.setId(r.getString("id"));
        user.setUsername(r.getString("username"));
        user.setDisplayName(r.getString("display_name"));
        user.setPasswordHash(r.getString("password_hash"));
        user.setCreatedAt(instant(r, "created_at"));
        return user;
    };

    private static final RowMapper<ChatGroup> GROUP = (r, n) -> {
        ChatGroup group = new ChatGroup();
        group.setId(r.getString("id"));
        group.setName(r.getString("name"));
        group.setAnnouncement(r.getString("announcement"));
        group.setOwnerId(r.getString("owner_id"));
        group.setInviteCode(r.getString("invite_code"));
        group.setBotEnabled(r.getBoolean("bot_enabled"));
        group.setNextSeq(r.getLong("next_seq"));
        group.setRole(r.getString("role"));
        group.setLastReadSeq(r.getLong("last_read_seq"));
        group.setUnreadCount(r.getLong("unread_count"));
        group.setCreatedAt(instant(r, "created_at"));
        return group;
    };

    private static final RowMapper<Member> MEMBER = (r, n) -> {
        Member member = new Member();
        member.setUserId(r.getString("user_id"));
        member.setDisplayName(r.getString("display_name"));
        member.setUsername(r.getString("username"));
        member.setRole(r.getString("role"));
        member.setJoinedAt(instant(r, "joined_at"));
        return member;
    };

    private static final RowMapper<Message> MESSAGE = (r, n) -> {
        Message message = new Message();
        message.setId(r.getString("id"));
        message.setGroupId(r.getString("group_id"));
        message.setSeq(r.getLong("seq"));
        message.setSenderId(r.getString("sender_id"));
        message.setSenderName(r.getString("sender_name"));
        message.setSenderType(r.getString("sender_type"));
        message.setContent(r.getString("content"));
        message.setClientRequestId(r.getString("client_request_id"));
        message.setMentionsBot(r.getBoolean("mentions_bot"));
        message.setSources(GroupJson.list(r.getString("sources"), Source.class));
        message.setCreatedAt(instant(r, "created_at"));
        return message;
    };

    private static final RowMapper<AiTask> TASK = (r, n) -> {
        AiTask task = new AiTask();
        task.setId(r.getString("id"));
        task.setGroupId(r.getString("group_id"));
        task.setUserId(r.getString("user_id"));
        task.setTaskType(r.getString("task_type"));
        task.setStatus(r.getString("status"));
        task.setSourceMessageId(r.getString("source_message_id"));
        task.setFromSeq(r.getLong("from_seq"));
        task.setToSeq(r.getLong("to_seq"));
        task.setResult(r.getString("result"));
        task.setErrorMessage(r.getString("error_message"));
        task.setCreatedAt(instant(r, "created_at"));
        task.setUpdatedAt(instant(r, "updated_at"));
        return task;
    };

    private static final RowMapper<Todo> TODO = (r, n) -> {
        Todo todo = new Todo();
        todo.setId(r.getString("id"));
        todo.setGroupId(r.getString("group_id"));
        todo.setTitle(r.getString("title"));
        todo.setAssigneeId(r.getString("assignee_id"));
        todo.setDueAt(instant(r, "due_at"));
        todo.setStatus(r.getString("status"));
        todo.setCreatedBy(r.getString("created_by"));
        todo.setSourceDraftId(r.getString("source_draft_id"));
        todo.setSourceMessageIds(GroupJson.list(r.getString("source_message_ids"), String.class));
        todo.setFingerprint(r.getString("fingerprint"));
        todo.setCreatedAt(instant(r, "created_at"));
        todo.setUpdatedAt(instant(r, "updated_at"));
        return todo;
    };

    private static final RowMapper<GroupFile> FILE = (r, n) -> {
        GroupFile file = new GroupFile();
        file.setId(r.getString("id"));
        file.setGroupId(r.getString("group_id"));
        file.setUploadedBy(r.getString("uploaded_by"));
        file.setName(r.getString("name"));
        file.setStorageName(r.getString("storage_name"));
        file.setContentType(r.getString("content_type"));
        file.setSizeBytes(r.getLong("size_bytes"));
        file.setVersion(r.getInt("version"));
        file.setStatus(r.getString("status"));
        file.setErrorMessage(r.getString("error_message"));
        file.setCreatedAt(instant(r, "created_at"));
        file.setDeletedAt(instant(r, "deleted_at"));
        return file;
    };
}
