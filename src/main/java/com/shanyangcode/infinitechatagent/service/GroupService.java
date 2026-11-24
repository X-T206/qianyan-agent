package com.shanyangcode.infinitechatagent.service;

import com.shanyangcode.infinitechatagent.Exception.BusinessException;
import com.shanyangcode.infinitechatagent.common.ErrorCode;
import com.shanyangcode.infinitechatagent.model.dto.GroupRequests;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.*;
import com.shanyangcode.infinitechatagent.repository.GroupRepository;
import jakarta.annotation.Resource;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class GroupService {

    @Resource
    private GroupRepository groupRepository;

    @Resource
    private GroupEventHub groupEventHub;

    @Resource
    private GroupAuthService groupAuthService;

    @Resource(name = "groupTransactionTemplate")
    private TransactionTemplate transaction;

    public List<ChatGroup> list(String userId) {
        return groupRepository.groups(userId);
    }

    public ChatGroup requireMember(String groupId, String userId) {
        ChatGroup group = groupRepository.groupForUser(groupId, userId);
        if (group == null) throw new BusinessException(ErrorCode.NO_AUTH_ERROR, "群组不存在或你已不在群内");
        return group;
    }

    public ChatGroup requireOwner(String groupId, String userId) {
        ChatGroup group = requireMember(groupId, userId);
        if (!userId.equals(group.getOwnerId())) throw new BusinessException(
            ErrorCode.NO_AUTH_ERROR,
            "仅群主可执行此操作"
        );
        return group;
    }

    public ChatGroup create(User user, String name) {
        groupAuthService.throttle("create-group:" + user.getId(), 5);
        ChatGroup group = new ChatGroup();
        group.setId(id());
        group.setName(text(name, "群名称", 80));
        group.setAnnouncement("");
        group.setOwnerId(user.getId());
        group.setInviteCode(inviteCode());
        group.setBotEnabled(true);
        group.setCreatedAt(Instant.now());
        transaction.executeWithoutResult(status -> {
            groupRepository.insertGroup(group);
            groupRepository.addMember(group.getId(), user.getId(), "OWNER", 0);
        });
        return requireMember(group.getId(), user.getId());
    }

    public ChatGroup join(User user, String code) {
        groupAuthService.throttle("join-group:" + user.getId(), 10);
        if (code == null || code.length() > 64) throw new BusinessException(ErrorCode.PARAMS_ERROR, "邀请码无效");
        ChatGroup target = groupRepository.groupByInvite(code.trim());
        if (target == null) throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "邀请码无效或已更新");
        transaction.executeWithoutResult(status -> {
            long seq = groupRepository.lockGroup(target.getId());
            if (groupRepository.groupForUser(target.getId(), user.getId()) == null) {
                if (groupRepository.members(target.getId()).size() >= 100) throw new BusinessException(
                    ErrorCode.OPERATION_ERROR,
                    "首版每群最多 100 位成员"
                );
                groupRepository.addMember(target.getId(), user.getId(), "MEMBER", seq);
            }
        });
        groupEventHub.publish(target.getId(), "members.updated", java.util.Map.of("groupId", target.getId()));
        return requireMember(target.getId(), user.getId());
    }

    public ChatGroup update(String groupId, User user, GroupRequests.Update request) {
        transaction.executeWithoutResult(status -> {
            groupRepository.lockGroup(groupId);
            ChatGroup group = requireOwner(groupId, user.getId());
            if (request.getName() != null) group.setName(text(request.getName(), "群名称", 80));
            if (request.getAnnouncement() != null) {
                if (request.getAnnouncement().length() > 2000) throw new BusinessException(
                    ErrorCode.PARAMS_ERROR,
                    "公告最多 2000 字"
                );
                group.setAnnouncement(request.getAnnouncement().trim());
            }
            if (request.getBotEnabled() != null) group.setBotEnabled(request.getBotEnabled());
            groupRepository.updateGroup(group);
        });
        groupEventHub.publish(groupId, "group.updated", java.util.Map.of("groupId", groupId));
        return requireMember(groupId, user.getId());
    }

    public String rotateInvite(String groupId, String userId) {
        requireOwner(groupId, userId);
        String code = inviteCode();
        groupRepository.updateInvite(groupId, code);
        return code;
    }

    public void removeMember(String groupId, String actorId, String memberId) {
        transaction.executeWithoutResult(status -> {
            groupRepository.lockGroup(groupId);
            ChatGroup group = requireMember(groupId, actorId);
            if (!actorId.equals(memberId)) requireOwner(groupId, actorId);
            if (group.getOwnerId().equals(memberId)) throw new BusinessException(
                ErrorCode.OPERATION_ERROR,
                "群主需要先转让群主身份再退出"
            );
            groupRepository.removeMember(groupId, memberId);
        });
        groupEventHub.disconnect(groupId, memberId);
        groupEventHub.publish(groupId, "members.updated", java.util.Map.of("groupId", groupId));
    }

    public void transferOwner(String groupId, String userId, String targetId) {
        transaction.executeWithoutResult(status -> {
            groupRepository.lockGroup(groupId);
            requireOwner(groupId, userId);
            requireMember(groupId, targetId);
            if (!userId.equals(targetId)) groupRepository.transferOwner(groupId, userId, targetId);
        });
        groupEventHub.publish(groupId, "members.updated", java.util.Map.of("groupId", groupId));
    }

    public List<Member> members(String groupId, String userId) {
        requireMember(groupId, userId);
        return groupRepository.members(groupId);
    }

    public List<Message> messages(String groupId, String userId, Long after, Long before, int limit) {
        requireMember(groupId, userId);
        if (
            limit < 1 ||
            limit > 200 ||
            (after != null && before != null) ||
            (after != null && after < 0) ||
            (before != null && before < 0)
        ) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "消息分页参数无效");
        }
        return after != null
            ? groupRepository.messagesAfter(groupId, after, limit)
            : groupRepository.messagesBefore(groupId, before == null ? Long.MAX_VALUE : before, limit);
    }

    public Message message(String groupId, String userId, String messageId) {
        requireMember(groupId, userId);
        Message message = groupRepository.message(groupId, messageId);
        if (message == null) throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "消息不存在");
        return message;
    }

    public SendResult send(String groupId, User user, GroupRequests.SendMessage request) {
        groupAuthService.throttle("send-message:" + user.getId(), 60);
        String content = text(request.getContent(), "消息", 8000);
        String requestId = text(request.getClientRequestId(), "请求标识", 64);
        AtomicBoolean inserted = new AtomicBoolean();
        SendResult result = transaction.execute(status -> {
            long seq = groupRepository.lockGroup(groupId);
            ChatGroup group = requireMember(groupId, user.getId());
            Message previous = groupRepository.messageByRequest(groupId, user.getId(), requestId);
            SendResult sent = new SendResult();
            if (previous != null) {
                if (!previous.getContent().equals(content) || previous.isMentionsBot() != request.isMentionsBot()) {
                    throw new BusinessException(ErrorCode.PARAMS_ERROR, "同一请求标识不能用于不同消息");
                }
                sent.setMessage(previous);
                sent.setTask(groupRepository.taskForMessage(previous.getId()));
                return sent;
            }
            if (request.isMentionsBot() && !group.isBotEnabled()) throw new BusinessException(
                ErrorCode.OPERATION_ERROR,
                "本群机器人已关闭"
            );
            if (request.isMentionsBot()) groupAuthService.throttle("ai:" + user.getId(), 10);
            Message message = new Message();
            message.setId(id());
            message.setGroupId(groupId);
            message.setSeq(seq + 1);
            message.setSenderId(user.getId());
            message.setSenderName(user.getDisplayName());
            message.setSenderType("USER");
            message.setContent(content);
            message.setClientRequestId(requestId);
            message.setMentionsBot(request.isMentionsBot());
            message.setCreatedAt(Instant.now());
            groupRepository.updateSequence(groupId, message.getSeq());
            groupRepository.insertMessage(message);
            sent.setMessage(message);
            if (request.isMentionsBot()) {
                AiTask task = task(groupId, user.getId(), "BOT", Math.max(0, message.getSeq() - 60), message.getSeq());
                task.setSourceMessageId(message.getId());
                groupRepository.insertTask(task);
                sent.setTask(task);
            }
            inserted.set(true);
            return sent;
        });
        if (inserted.get()) groupEventHub.publish(groupId, "message.created", result.getMessage());
        return result;
    }

    public Message appendBot(String groupId, String actorId, String taskId, String content, List<Source> sources) {
        Message message = transaction.execute(status -> {
            long seq = groupRepository.lockGroup(groupId);
            requireMember(groupId, actorId);
            Message previous = groupRepository.botMessage(groupId, taskId);
            if (previous != null) return previous;
            Message bot = new Message();
            bot.setId(id());
            bot.setGroupId(groupId);
            bot.setSeq(seq + 1);
            bot.setSenderName("千言");
            bot.setSenderType("BOT");
            bot.setContent(content);
            bot.setClientRequestId(taskId);
            bot.setSources(sources);
            bot.setCreatedAt(Instant.now());
            groupRepository.updateSequence(groupId, bot.getSeq());
            groupRepository.insertMessage(bot);
            return bot;
        });
        groupEventHub.publish(groupId, "message.created", message);
        return message;
    }

    public void markRead(String groupId, String userId, long seq) {
        ChatGroup group = requireMember(groupId, userId);
        if (seq < 0 || seq > group.getNextSeq()) throw new BusinessException(
            ErrorCode.PARAMS_ERROR,
            "已读位置超出消息范围"
        );
        groupRepository.markRead(groupId, userId, seq);
        groupEventHub.publishPrivate(groupId, userId, "read.updated", java.util.Map.of("seq", seq));
    }

    public static AiTask task(String groupId, String userId, String type, long from, long to) {
        AiTask task = new AiTask();
        task.setId(id());
        task.setGroupId(groupId);
        task.setUserId(userId);
        task.setTaskType(type);
        task.setStatus("QUEUED");
        task.setFromSeq(from);
        task.setToSeq(to);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(task.getCreatedAt());
        return task;
    }

    public static String text(String value, String label, int max) {
        if (value == null || value.isBlank() || value.length() > max) throw new BusinessException(
            ErrorCode.PARAMS_ERROR,
            label + "不能为空且最多 " + max + " 个字符"
        );
        return value.trim();
    }

    public static String id() {
        return UUID.randomUUID().toString();
    }

    private static String inviteCode() {
        byte[] bytes = new byte[18];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
