package com.shanyangcode.infinitechatagent.group;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.shanyangcode.infinitechatagent.Exception.BusinessException;
import com.shanyangcode.infinitechatagent.common.GroupJson;
import com.shanyangcode.infinitechatagent.model.dto.GroupRequests;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.*;
import com.shanyangcode.infinitechatagent.service.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class GroupTodoServiceTest {

    GroupServiceTest fixture;
    GroupTodoService todos;
    String groupId;
    Message message;

    @BeforeEach
    void setUp() {
        fixture = new GroupServiceTest();
        fixture.setUp();
        groupId = fixture.groupWithMember();
        message = fixture.groups
            .send(groupId, fixture.owner, fixture.request("我负责整理部署文档", "task-source"))
            .getMessage();
        todos = new GroupTodoService();
        ReflectionTestUtils.setField(todos, "groupRepository", fixture.repository);
        ReflectionTestUtils.setField(todos, "groupService", fixture.groups);
        ReflectionTestUtils.setField(todos, "groupEventHub", mock(GroupEventHub.class));
        ReflectionTestUtils.setField(todos, "transaction", ReflectionTestUtils.getField(fixture.groups, "transaction"));
    }

    List<TodoDraft> drafts(String taskId) {
        return todos.validateDrafts(
            groupId,
            GroupJson.write(
                Map.of(
                    "drafts",
                    List.of(
                        Map.of(
                            "title",
                            "整理部署文档",
                            "assigneeId",
                            fixture.owner.getId(),
                            "dueAt",
                            "",
                            "sourceMessageIds",
                            List.of(message.getId())
                        )
                    )
                )
            ),
            List.of(message),
            taskId
        );
    }

    @Test
    void extractionIsOnlyADraftAndUnknownAssigneesDatesAndSourcesAreNotInvented() {
        var valid = drafts("draft-task");
        assertThat(valid).hasSize(1);
        assertThat(valid.get(0).getDueAt()).isNull();
        assertThat(todos.list(groupId, fixture.owner.getId())).isEmpty();
        String invalid = "{\"drafts\":[{\"title\":\"伪造任务\",\"sourceMessageIds\":[\"foreign-id\"]}]}";
        assertThat(todos.validateDrafts(groupId, invalid, List.of(message), "task")).isEmpty();
        String unknown = GroupJson.write(
            Map.of(
                "drafts",
                List.of(
                    Map.of(
                        "title",
                        "整理文档",
                        "assigneeId",
                        "outsider",
                        "dueAt",
                        "明天",
                        "sourceMessageIds",
                        List.of(message.getId())
                    )
                )
            )
        );
        var draft = todos.validateDrafts(groupId, unknown, List.of(message), "task").get(0);
        assertThat(draft.getAssigneeId()).isNull();
        assertThat(draft.getDueAt()).isNull();
    }

    @Test
    void confirmationIsPrivateAndIdempotentAndPreservesOriginalSources() {
        var task = GroupService.task(groupId, fixture.member.getId(), "EXTRACT_TODOS", 0, message.getSeq());
        fixture.repository.insertTask(task);
        var drafts = drafts(task.getId());
        fixture.repository.finishTask(task.getId(), "COMPLETED", GroupJson.write(Map.of("drafts", drafts)), null);
        GroupRequests.ConfirmTodos request = new GroupRequests.ConfirmTodos();
        request.setTaskId(task.getId());
        request.setDrafts(drafts);
        assertThatThrownBy(() -> todos.confirm(groupId, fixture.owner.getId(), request)).isInstanceOf(
            BusinessException.class
        );
        drafts.get(0).setSourceMessageIds(List.of("a-client-cannot-forge-provenance"));
        var first = todos.confirm(groupId, fixture.member.getId(), request);
        var second = todos.confirm(groupId, fixture.member.getId(), request);
        assertThat(second.get(0).getId()).isEqualTo(first.get(0).getId());
        assertThat(first.get(0).getSourceMessageIds()).containsExactly(message.getId());
        assertThat(todos.list(groupId, fixture.member.getId())).hasSize(1);
        var update = new GroupRequests.UpdateTodo();
        update.setStatus("COMPLETED");
        assertThat(todos.update(groupId, fixture.owner.getId(), first.get(0).getId(), update).getStatus()).isEqualTo(
            "COMPLETED"
        );
    }
}
