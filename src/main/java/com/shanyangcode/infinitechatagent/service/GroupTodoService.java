package com.shanyangcode.infinitechatagent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shanyangcode.infinitechatagent.Exception.BusinessException;
import com.shanyangcode.infinitechatagent.common.ErrorCode;
import com.shanyangcode.infinitechatagent.common.GroupJson;
import com.shanyangcode.infinitechatagent.model.dto.GroupRequests;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.*;
import com.shanyangcode.infinitechatagent.repository.GroupRepository;
import jakarta.annotation.Resource;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class GroupTodoService {

    @Resource
    private GroupRepository groupRepository;

    @Resource
    private GroupService groupService;

    @Resource
    private GroupEventHub groupEventHub;

    @Resource(name = "groupTransactionTemplate")
    private TransactionTemplate transaction;

    public List<Todo> list(String groupId, String userId) {
        groupService.requireMember(groupId, userId);
        return groupRepository.todos(groupId);
    }

    public List<TodoDraft> validateDrafts(String groupId, String json, List<Message> messages, String taskId) {
        JsonNode root;
        try {
            root = GroupJson.MAPPER.readTree(stripFence(json));
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "模型未返回有效待办草稿，请重试");
        }
        if (root == null || !root.path("drafts").isArray()) throw new BusinessException(
            ErrorCode.OPERATION_ERROR,
            "待办草稿格式无效，请重试"
        );
        Set<String> messageIds = messages.stream().map(Message::getId).collect(Collectors.toSet());
        Map<String, String> members = groupRepository
            .members(groupId)
            .stream()
            .collect(Collectors.toMap(Member::getUserId, Member::getDisplayName));
        List<TodoDraft> drafts = new ArrayList<>();
        for (JsonNode node : root.path("drafts")) {
            if (drafts.size() >= 30) break;
            String title = node.path("title").asText("").trim();
            if (title.isBlank() || title.length() > 500 || !node.path("sourceMessageIds").isArray()) continue;
            List<String> sourceIds = new ArrayList<>();
            for (JsonNode id : node.path("sourceMessageIds")) if (id.isTextual()) sourceIds.add(id.asText());
            sourceIds = sourceIds.stream().distinct().sorted().toList();
            if (sourceIds.isEmpty() || sourceIds.size() > 20 || !messageIds.containsAll(sourceIds)) continue;
            TodoDraft draft = new TodoDraft();
            draft.setDraftId(taskId + ":" + drafts.size());
            draft.setTitle(title);
            draft.setSourceMessageIds(sourceIds);
            String assignee = node.path("assigneeId").asText(null);
            if (members.containsKey(assignee)) {
                draft.setAssigneeId(assignee);
                draft.setAssigneeName(members.get(assignee));
            }
            String due = node.path("dueAt").asText(null);
            try {
                draft.setDueAt(due == null || due.isBlank() ? null : parseDueAt(due).toString());
            } catch (BusinessException e) {
                draft.setDueAt(null);
            }
            Todo existing = groupRepository.todoByFingerprint(groupId, fingerprint(title, sourceIds));
            if (existing != null) draft.setExistingTodoId(existing.getId());
            drafts.add(draft);
        }
        return drafts;
    }

    public List<Todo> confirm(String groupId, String userId, GroupRequests.ConfirmTodos request) {
        groupService.requireMember(groupId, userId);
        AiTask task = groupRepository.task(request.getTaskId());
        if (
            task == null ||
            !groupId.equals(task.getGroupId()) ||
            !userId.equals(task.getUserId()) ||
            !"EXTRACT_TODOS".equals(task.getTaskType()) ||
            !"COMPLETED".equals(task.getStatus())
        ) {
            throw new BusinessException(ErrorCode.NO_AUTH_ERROR, "只能确认自己的已完成待办草稿");
        }
        if (
            request.getDrafts() == null || request.getDrafts().isEmpty() || request.getDrafts().size() > 30
        ) throw new BusinessException(ErrorCode.PARAMS_ERROR, "请选择 1～30 条草稿");
        List<TodoDraft> originals;
        try {
            originals = GroupJson.MAPPER.readerForListOf(TodoDraft.class).readValue(
                GroupJson.MAPPER.readTree(task.getResult()).path("drafts")
            );
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "草稿已失效，请重新提取");
        }
        Map<String, TodoDraft> allowed = originals
            .stream()
            .collect(Collectors.toMap(TodoDraft::getDraftId, draft -> draft));
        List<Todo> result = transaction.execute(status -> {
            groupRepository.lockGroup(groupId);
            groupService.requireMember(groupId, userId);
            List<Todo> confirmed = new ArrayList<>();
            for (TodoDraft input : request.getDrafts()) {
                TodoDraft original = allowed.get(input.getDraftId());
                if (original == null) throw new BusinessException(ErrorCode.PARAMS_ERROR, "草稿来源无效");
                Todo existing = groupRepository.todoByDraft(groupId, original.getDraftId());
                String title = GroupService.text(input.getTitle(), "任务内容", 500);
                String fingerprint = fingerprint(title, original.getSourceMessageIds());
                if (existing == null) existing = groupRepository.todoByFingerprint(groupId, fingerprint);
                if (existing != null) {
                    confirmed.add(existing);
                    continue;
                }
                String assigneeId = optionalAssignee(groupId, input.getAssigneeId());
                for (String id : original.getSourceMessageIds()) groupService.message(groupId, userId, id);
                Todo todo = new Todo();
                todo.setId(GroupService.id());
                todo.setGroupId(groupId);
                todo.setTitle(title);
                todo.setAssigneeId(assigneeId);
                todo.setDueAt(parseDueAt(input.getDueAt()));
                todo.setStatus("PENDING");
                todo.setCreatedBy(userId);
                todo.setSourceDraftId(original.getDraftId());
                todo.setSourceMessageIds(original.getSourceMessageIds());
                todo.setFingerprint(fingerprint);
                todo.setCreatedAt(Instant.now());
                todo.setUpdatedAt(todo.getCreatedAt());
                groupRepository.insertTodo(todo);
                confirmed.add(todo);
            }
            return confirmed
                .stream()
                .collect(Collectors.toMap(Todo::getId, todo -> todo, (a, b) -> a, LinkedHashMap::new))
                .values()
                .stream()
                .toList();
        });
        groupEventHub.publish(groupId, "todos.updated", Map.of("groupId", groupId));
        return result;
    }

    public Todo update(String groupId, String userId, String todoId, GroupRequests.UpdateTodo input) {
        Todo result = transaction.execute(status -> {
            groupRepository.lockGroup(groupId);
            ChatGroup group = groupService.requireMember(groupId, userId);
            Todo todo = groupRepository.todo(groupId, todoId);
            if (todo == null) throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "待办不存在");
            if (
                !userId.equals(todo.getCreatedBy()) &&
                !userId.equals(todo.getAssigneeId()) &&
                !userId.equals(group.getOwnerId())
            ) throw new BusinessException(ErrorCode.NO_AUTH_ERROR, "仅创建者、负责人或群主可以修改待办");
            if (input.getTitle() != null) todo.setTitle(GroupService.text(input.getTitle(), "任务内容", 500));
            if (input.getStatus() != null) {
                if (
                    !Set.of("PENDING", "IN_PROGRESS", "COMPLETED", "CANCELLED").contains(input.getStatus())
                ) throw new BusinessException(ErrorCode.PARAMS_ERROR, "待办状态无效");
                todo.setStatus(input.getStatus());
            }
            if (input.getAssigneeId() != null) todo.setAssigneeId(optionalAssignee(groupId, input.getAssigneeId()));
            if (input.getDueAt() != null) todo.setDueAt(parseDueAt(input.getDueAt()));
            todo.setUpdatedAt(Instant.now());
            groupRepository.updateTodo(todo);
            return todo;
        });
        groupEventHub.publish(groupId, "todos.updated", Map.of("groupId", groupId));
        return result;
    }

    private String optionalAssignee(String groupId, String id) {
        if (id == null || id.isBlank()) return null;
        groupService.requireMember(groupId, id);
        return id;
    }

    public static Instant parseDueAt(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeException ignored) {
            try {
                return LocalDateTime.parse(value).atZone(ZoneId.of("Asia/Shanghai")).toInstant();
            } catch (DateTimeException e) {
                throw new BusinessException(ErrorCode.PARAMS_ERROR, "截止时间格式无效");
            }
        }
    }

    private static String fingerprint(String title, List<String> sourceIds) {
        return GroupAuthService.digest(
            title.toLowerCase(Locale.ROOT).replaceAll("[\\p{P}\\s]+", "") +
                ":" +
                String.join(",", sourceIds.stream().sorted().toList())
        );
    }

    private static String stripFence(String value) {
        String text = value == null ? "" : value.trim();
        if (text.startsWith("```")) {
            int newline = text.indexOf('\n');
            int end = text.lastIndexOf("```");
            if (newline >= 0 && end > newline) text = text.substring(newline + 1, end).trim();
        }
        return text;
    }
}
