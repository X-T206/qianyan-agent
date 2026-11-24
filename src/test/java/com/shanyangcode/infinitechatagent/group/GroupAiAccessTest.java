package com.shanyangcode.infinitechatagent.group;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.shanyangcode.infinitechatagent.Exception.BusinessException;
import com.shanyangcode.infinitechatagent.model.dto.GroupRequests;
import com.shanyangcode.infinitechatagent.service.*;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class GroupAiAccessTest {

    private GroupServiceTest fixture;
    private GroupAiService ai;
    private String groupId;

    @BeforeEach
    void setUp() {
        fixture = new GroupServiceTest();
        fixture.setUp();
        groupId = fixture.groupWithMember();
        ai = new GroupAiService();
        ReflectionTestUtils.setField(ai, "groupRepository", fixture.repository);
        ReflectionTestUtils.setField(ai, "groupService", fixture.groups);
        ReflectionTestUtils.setField(ai, "groupAuthService", mock(GroupAuthService.class));
        ReflectionTestUtils.setField(ai, "executor", (Executor) runnable -> {});
        ReflectionTestUtils.setField(ai, "transaction", ReflectionTestUtils.getField(fixture.groups, "transaction"));
    }

    @Test
    void privateSummaryIsInvisibleToOtherMembersAndSnapshotDoesNotFollowNewMessages() {
        fixture.groups.send(groupId, fixture.owner, fixture.request("摘要中的消息", "one"));
        var first = ai.requestRange(groupId, fixture.member.getId(), "SUMMARIZE", new GroupRequests.AiRange());
        fixture.groups.send(groupId, fixture.owner, fixture.request("之后的新消息", "two"));
        assertThat(first.getFromSeq()).isZero();
        assertThat(first.getToSeq()).isEqualTo(1);
        assertThat(ai.get(first.getId(), fixture.member.getId()).getId()).isEqualTo(first.getId());
        assertThatThrownBy(() -> ai.get(first.getId(), fixture.owner.getId())).isInstanceOf(BusinessException.class);
        assertThat(ai.list(groupId, fixture.owner.getId())).isEmpty();
        assertThat(fixture.groups.requireMember(groupId, fixture.member.getId()).getLastReadSeq()).isZero();
    }

    @Test
    void sameRangeDoesNotStartDuplicateTasksAndFutureRangesAreRejected() {
        fixture.groups.send(groupId, fixture.owner, fixture.request("消息", "one"));
        var range = new GroupRequests.AiRange();
        range.setFromSeq(0L);
        range.setToSeq(1L);
        var first = ai.requestRange(groupId, fixture.member.getId(), "EXTRACT_TODOS", range);
        assertThat(ai.requestRange(groupId, fixture.member.getId(), "EXTRACT_TODOS", range).getId()).isEqualTo(
            first.getId()
        );
        range.setToSeq(100L);
        assertThatThrownBy(() -> ai.requestRange(groupId, fixture.member.getId(), "SUMMARIZE", range)).isInstanceOf(
            BusinessException.class
        );
    }

    @Test
    void disablingBotRejectsNewTasksWithoutBlockingOrdinaryMessages() {
        var update = new GroupRequests.Update();
        update.setBotEnabled(false);
        fixture.groups.update(groupId, fixture.owner, update);
        assertThatThrownBy(() ->
            ai.requestRange(groupId, fixture.member.getId(), "SUMMARIZE", new GroupRequests.AiRange())
        ).isInstanceOf(BusinessException.class);
        assertThat(
            fixture.groups.send(groupId, fixture.member, fixture.request("普通消息", "ordinary")).getMessage()
        ).isNotNull();
    }
}
