package com.shanyangcode.infinitechatagent.service;

import com.shanyangcode.infinitechatagent.Exception.BusinessException;
import com.shanyangcode.infinitechatagent.ai.GroupChatAgent;
import com.shanyangcode.infinitechatagent.ai.GroupTaskAgent;
import com.shanyangcode.infinitechatagent.common.ErrorCode;
import com.shanyangcode.infinitechatagent.common.GroupJson;
import com.shanyangcode.infinitechatagent.model.dto.GroupRequests;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.*;
import com.shanyangcode.infinitechatagent.monitor.GroupModelContext;
import com.shanyangcode.infinitechatagent.repository.GroupRepository;
import com.shanyangcode.infinitechatagent.tools.GroupFileReadingTools;
import com.shanyangcode.infinitechatagent.tools.GroupQueryTools;
import com.shanyangcode.infinitechatagent.tools.TimeTool;
import dev.langchain4j.community.store.memory.chat.redis.RedisChatMemoryStore;
import dev.langchain4j.mcp.McpToolProvider;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.service.AiServices;
import jakarta.annotation.Resource;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Slf4j
public class GroupAiService {

    @Resource
    private GroupRepository groupRepository;

    @Resource
    private GroupService groupService;

    @Resource
    private GroupTodoService groupTodoService;

    @Resource
    private GroupFileService groupFileService;

    @Resource
    private GroupFileReadingService groupFileReadingService;

    @Resource
    private GroupAuthService groupAuthService;

    @Resource
    private GroupEventHub groupEventHub;

    @Resource
    private ChatModel chatModel;

    @Resource
    private StreamingChatModel streamingChatModel;

    @Resource
    private RedisChatMemoryStore redisChatMemoryStore;

    @Resource
    private McpToolProvider mcpToolProvider;

    @Resource(name = "groupExecutor")
    private Executor executor;

    @Resource(name = "groupModelExecutor")
    private Executor modelExecutor;

    @Resource(name = "groupTransactionTemplate")
    private TransactionTemplate transaction;

    @Value("${group.ai.max-messages:2000}")
    private int maxMessages = 2000;

    @Value("${group.ai.timeout-seconds:120}")
    private int timeoutSeconds = 120;

    private final Object[] groupLocks = java.util.stream.IntStream.range(0, 64)
        .mapToObj(i -> new Object())
        .toArray();

    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterruptedWork() {
        groupRepository.recoverTasks();
        groupFileService.recoverInterruptedFiles();
    }

    public AiTask requestRange(String groupId, String userId, String type, GroupRequests.AiRange range) {
        groupAuthService.throttle("ai:" + userId, 10);
        AiTask task = transaction.execute(status -> {
            groupRepository.lockGroup(groupId);
            ChatGroup group = groupService.requireMember(groupId, userId);
            if (!group.isBotEnabled()) throw new BusinessException(ErrorCode.OPERATION_ERROR, "本群机器人已关闭");
            long from = range.getFromSeq() == null
                ? ("SUMMARIZE".equals(type) ? group.getLastReadSeq() : Math.max(0, group.getNextSeq() - 100))
                : range.getFromSeq();
            long to = range.getToSeq() == null ? group.getNextSeq() : range.getToSeq();
            if (from < 0 || to < from || to > group.getNextSeq()) throw new BusinessException(
                ErrorCode.PARAMS_ERROR,
                "消息范围无效"
            );
            if (to - from > maxMessages) throw new BusinessException(
                ErrorCode.PARAMS_ERROR,
                "单次最多处理 " + maxMessages + " 条消息，请缩小范围"
            );
            AiTask previous = groupRepository.taskForRange(groupId, userId, type, from, to);
            if (previous != null) return previous;
            AiTask created = GroupService.task(groupId, userId, type, from, to);
            groupRepository.insertTask(created);
            return created;
        });
        dispatch(task);
        return task;
    }

    public AiTask get(String taskId, String userId) {
        AiTask task = groupRepository.task(taskId);
        if (task == null) throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "任务不存在");
        groupService.requireMember(task.getGroupId(), userId);
        if (!"BOT".equals(task.getTaskType()) && !userId.equals(task.getUserId())) throw new BusinessException(
            ErrorCode.NO_AUTH_ERROR,
            "不能查看其他成员的私人任务"
        );
        return task;
    }

    public List<AiTask> list(String groupId, String userId) {
        groupService.requireMember(groupId, userId);
        return groupRepository.visibleTasks(groupId, userId);
    }

    public AiTask retry(String taskId, String userId) {
        AiTask task = get(taskId, userId);
        if (!userId.equals(task.getUserId())) throw new BusinessException(
            ErrorCode.NO_AUTH_ERROR,
            "只能重试自己的任务"
        );
        if (!groupService.requireMember(task.getGroupId(), userId).isBotEnabled()) throw new BusinessException(
            ErrorCode.OPERATION_ERROR,
            "本群机器人已关闭"
        );
        groupAuthService.throttle("ai:" + userId, 10);
        if ("FAILED".equals(task.getStatus())) {
            groupRepository.retryTask(taskId);
            task = groupRepository.task(taskId);
            dispatch(task);
        }
        return task;
    }

    public void dispatch(AiTask task) {
        if (task == null || !"QUEUED".equals(task.getStatus())) return;
        try {
            executor.execute(() -> process(task.getId()));
        } catch (RejectedExecutionException e) {
            groupRepository.finishTask(task.getId(), "FAILED", null, "任务队列已满，请稍后重试");
            changed(groupRepository.task(task.getId()));
        }
    }

    void process(String taskId) {
        AiTask task = groupRepository.task(taskId);
        if (task == null) return;
        synchronized (groupLocks[Math.floorMod(task.getGroupId().hashCode(), groupLocks.length)]) {
            if (!groupRepository.startTask(taskId)) return;
            task = groupRepository.task(taskId);
            changed(task);
            try {
                ChatGroup group = groupService.requireMember(task.getGroupId(), task.getUserId());
                if (!group.isBotEnabled()) throw new BusinessException(ErrorCode.OPERATION_ERROR, "本群机器人已关闭");
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
                String result = switch (task.getTaskType()) {
                    case "BOT" -> answer(task, group);
                    case "SUMMARIZE" -> summarize(task, deadline);
                    case "EXTRACT_TODOS" -> extract(task, deadline);
                    default -> throw new IllegalStateException("Unknown group task");
                };
                groupService.requireMember(task.getGroupId(), task.getUserId());
                groupRepository.finishTask(taskId, "COMPLETED", result, null);
            } catch (Exception e) {
                String message = e instanceof BusinessException ? e.getMessage() : "机器人处理失败或超时，请稍后重试";
                groupRepository.finishTask(taskId, "FAILED", null, message);
                log.warn(
                    "Group AI task failed | taskId={} | type={} | errorType={}",
                    taskId,
                    task.getTaskType(),
                    e.getClass().getSimpleName()
                );
            }
            changed(groupRepository.task(taskId));
        }
    }

    private String answer(AiTask task, ChatGroup group) {
        List<Source> sources = new CopyOnWriteArrayList<>();
        try (var reading = groupFileReadingService.open(task.getGroupId(), task.getUserId(), sources)) {
            return answer(task, group, reading, sources);
        }
    }

    private String answer(
        AiTask task,
        ChatGroup group,
        GroupFileReadingService.ReadingSession reading,
        List<Source> sources
    ) {
        Message question = groupRepository.message(task.getGroupId(), task.getSourceMessageId());
        if (question == null) throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "提问消息不存在");
        List<Message> candidates = snapshot(task)
            .stream()
            .filter(message -> "USER".equals(message.getSenderType()) && !message.getId().equals(question.getId()))
            .toList();
        List<Message> history = new ArrayList<>();
        int historyChars = 0;
        for (int index = candidates.size() - 1; index >= 0; index--) {
            Message message = candidates.get(index);
            if (historyChars + message.getContent().length() > 16_000) break;
            history.add(0, message);
            historyChars += message.getContent().length();
        }
        String fileScope = fileScope(task.getGroupId());
        history
            .stream()
            .filter(message -> "USER".equals(message.getSenderType()))
            .forEach(message -> sources.add(GroupQueryTools.messageSource(message)));
        GroupModelContext modelContext = new GroupModelContext(task);
        var builder = AiServices.builder(GroupChatAgent.class)
            .chatModel(modelContext.wrap(chatModel))
            .streamingChatModel(modelContext.wrap(streamingChatModel))
            .maxSequentialToolsInvocations(12)
            .chatMemoryProvider(memoryId ->
                MessageWindowChatMemory.builder()
                    .id(memoryId)
                    .maxMessages(20)
                    .chatMemoryStore(redisChatMemoryStore)
                    .build()
            )
            .tools(
                new TimeTool(),
                new GroupFileReadingTools(reading),
                new GroupQueryTools(
                    task.getGroupId(),
                    task.getUserId(),
                    task.getToSeq(),
                    groupService,
                    groupRepository,
                    groupFileService,
                    sources
                )
            );
        if (
            Pattern.compile("联网|搜索网页|web search|search the web", Pattern.CASE_INSENSITIVE)
                .matcher(question.getContent())
                .find()
        ) builder.toolProvider(mcpToolProvider);
        GroupChatAgent agent = builder.build();
        groupEventHub.publish(
            task.getGroupId(),
            "bot.started",
            Map.of("taskId", task.getId(), "status", "正在检索本群资料")
        );
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("question", question.getContent());
        context.put("groupName", group.getName());
        context.put("askedAt", question.getCreatedAt());
        context.put("messages", history);
        StringBuilder text = new StringBuilder();
        agent
            .chat("group:" + task.getGroupId() + ":files:" + fileScope + ":public", GroupJson.write(context))
            .doOnNext(chunk -> {
                if (text.length() + chunk.length() > 16_000) throw new BusinessException(
                    ErrorCode.OPERATION_ERROR,
                    "回答过长，请缩小问题范围"
                );
                text.append(chunk);
                groupEventHub.publish(task.getGroupId(), "bot.delta", Map.of("taskId", task.getId(), "text", chunk));
            })
            .then()
            .block(Duration.ofSeconds(timeoutSeconds));
        if (text.toString().isBlank()) throw new BusinessException(
            ErrorCode.OPERATION_ERROR,
            "机器人没有返回内容，请重试"
        );
        if (!fileScope.equals(fileScope(task.getGroupId()))) throw new BusinessException(
            ErrorCode.OPERATION_ERROR,
            "群文件已变更，请重新提问"
        );
        List<Source> used = sources
            .stream()
            .collect(
                Collectors.toMap(
                    source ->
                        source.getType() +
                        ":" +
                        source.getId() +
                        ":" +
                        source.getPage() +
                        ":" +
                        source.getLineStart() +
                        ":" +
                        source.getLineEnd(),
                    source -> source,
                    (a, b) -> a,
                    LinkedHashMap::new
                )
            )
            .values()
            .stream()
            .filter(
                source ->
                    text.indexOf("[[" + ("FILE".equals(source.getType()) ? "F:" : "M:") + source.getId() + "]]") >= 0
            )
            .limit(30)
            .toList();
        for (Source source : used) {
            if ("FILE".equals(source.getType())) {
                GroupFile file = groupRepository.file(task.getGroupId(), source.getId());
                if (
                    file == null || file.getVersion() != source.getVersion() || !"READY".equals(file.getStatus())
                ) throw new BusinessException(ErrorCode.OPERATION_ERROR, "引用文件已变更，请重新提问");
            }
        }
        Message reply = groupService.appendBot(
            task.getGroupId(),
            task.getUserId(),
            task.getId(),
            text.toString(),
            used
        );
        return GroupJson.write(Map.of("messageId", reply.getId()));
    }

    private String summarize(AiTask task, long deadline) {
        List<Message> messages = snapshot(task)
            .stream()
            .filter(
                message -> "USER".equals(message.getSenderType()) && !task.getUserId().equals(message.getSenderId())
            )
            .toList();
        String summary = messages.isEmpty()
            ? "未读消息中暂无其他成员的新讨论。"
            : summarizeChunks(messages, deadline, task);
        return GroupJson.write(
            Map.of(
                "summary",
                summary,
                "sources",
                messages.stream().map(GroupQueryTools::messageSource).toList(),
                "fromSeq",
                task.getFromSeq(),
                "toSeq",
                task.getToSeq(),
                "messageCount",
                messages.size()
            )
        );
    }

    private String summarizeChunks(List<Message> messages, long deadline, AiTask task) {
        List<List<Message>> chunks = chunks(messages, 12_000);
        List<String> summaries = new ArrayList<>();
        for (List<Message> chunk : chunks)
            summaries.add(complete(Map.of("operation", "SUMMARIZE", "messages", chunk), deadline, task));
        while (summaries.size() > 1) {
            List<String> next = new ArrayList<>();
            for (int i = 0; i < summaries.size(); i += 5) next.add(
                complete(
                    Map.of(
                        "operation",
                        "MERGE_SUMMARIES",
                        "summaries",
                        summaries.subList(i, Math.min(i + 5, summaries.size()))
                    ),
                    deadline,
                    task
                )
            );
            summaries = next;
        }
        return summaries.get(0);
    }

    private String extract(AiTask task, long deadline) {
        List<Message> messages = snapshot(task)
            .stream()
            .filter(message -> "USER".equals(message.getSenderType()))
            .toList();
        List<TodoDraft> drafts = new ArrayList<>();
        for (List<Message> chunk : chunks(messages, 12_000)) {
            String raw = complete(
                Map.of(
                    "operation",
                    "EXTRACT_TODOS",
                    "messages",
                    chunk,
                    "members",
                    groupRepository.members(task.getGroupId())
                ),
                deadline,
                task
            );
            List<TodoDraft> found = groupTodoService.validateDrafts(task.getGroupId(), raw, chunk, task.getId());
            for (TodoDraft draft : found) {
                draft.setDraftId(task.getId() + ":" + drafts.size());
                drafts.add(draft);
                if (drafts.size() > 30) throw new BusinessException(
                    ErrorCode.OPERATION_ERROR,
                    "候选待办超过 30 项，请缩小提取范围"
                );
            }
        }
        return GroupJson.write(Map.of("drafts", drafts, "fromSeq", task.getFromSeq(), "toSeq", task.getToSeq()));
    }

    private String complete(Object context, long deadline, AiTask task) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw new BusinessException(
            ErrorCode.OPERATION_ERROR,
            "整理内容较多或模型超时，请缩小消息范围后重试"
        );
        FutureTask<String> call = new FutureTask<>(() ->
            AiServices.builder(GroupTaskAgent.class)
                .chatModel(new GroupModelContext(task).wrap(chatModel))
                .build()
                .execute(GroupJson.write(context))
        );
        try {
            modelExecutor.execute(call);
            String result = call.get(remaining, TimeUnit.NANOSECONDS);
            if (result == null || result.isBlank() || result.length() > 30_000) throw new BusinessException(
                ErrorCode.OPERATION_ERROR,
                "模型返回内容为空或过长，请缩小范围重试"
            );
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "任务已中断，请重试");
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "模型处理失败或超时，请缩小范围后重试");
        } finally {
            call.cancel(true);
        }
    }

    private String fileScope(String groupId) {
        return GroupAuthService.digest(
            groupRepository
                .files(groupId)
                .stream()
                .filter(file -> "READY".equals(file.getStatus()))
                .map(file -> file.getId() + ":" + file.getVersion())
                .sorted()
                .collect(Collectors.joining(","))
        );
    }

    private List<Message> snapshot(AiTask task) {
        List<Message> messages = groupRepository.messagesBetween(
            task.getGroupId(),
            task.getFromSeq(),
            task.getToSeq(),
            maxMessages + 1
        );
        if (messages.size() > maxMessages) throw new BusinessException(
            ErrorCode.PARAMS_ERROR,
            "消息过多，请缩小处理范围"
        );
        return messages;
    }

    private static List<List<Message>> chunks(List<Message> messages, int maxChars) {
        List<List<Message>> result = new ArrayList<>();
        List<Message> current = new ArrayList<>();
        int count = 0;
        for (Message message : messages) {
            int size = message.getContent().length() + 250;
            if (!current.isEmpty() && count + size > maxChars) {
                result.add(current);
                current = new ArrayList<>();
                count = 0;
            }
            current.add(message);
            count += size;
        }
        if (!current.isEmpty()) result.add(current);
        return result;
    }

    private void changed(AiTask task) {
        groupEventHub.publishPrivate(
            task.getGroupId(),
            "BOT".equals(task.getTaskType()) ? null : task.getUserId(),
            "task.updated",
            task
        );
    }
}
