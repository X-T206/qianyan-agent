package com.shanyangcode.infinitechatagent.group;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.shanyangcode.infinitechatagent.Exception.BusinessException;
import com.shanyangcode.infinitechatagent.model.dto.GroupRequests;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.*;
import com.shanyangcode.infinitechatagent.repository.GroupRepository;
import com.shanyangcode.infinitechatagent.service.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

class GroupServiceTest {

    GroupService groups;
    GroupRepository repository;
    User owner;
    User member;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
            "sa",
            ""
        );
        new ResourceDatabasePopulator(new ClassPathResource("db/group-schema.sql")).execute(dataSource);
        repository = new GroupRepository();
        ReflectionTestUtils.setField(repository, "jdbc", new JdbcTemplate(dataSource));
        groups = new GroupService();
        ReflectionTestUtils.setField(groups, "groupRepository", repository);
        ReflectionTestUtils.setField(groups, "groupAuthService", mock(GroupAuthService.class));
        ReflectionTestUtils.setField(groups, "groupEventHub", mock(GroupEventHub.class));
        ReflectionTestUtils.setField(
            groups,
            "transaction",
            new TransactionTemplate(new DataSourceTransactionManager(dataSource))
        );
        owner = user("owner");
        member = user("member");
    }

    User user(String username) {
        User user = new User();
        user.setId(UUID.randomUUID().toString());
        user.setUsername(username);
        user.setDisplayName(username);
        user.setPasswordHash("not-used-in-group-tests");
        user.setCreatedAt(Instant.now());
        repository.insertUser(user);
        return user;
    }

    String groupWithMember() {
        ChatGroup group = groups.create(owner, "开发群");
        groups.join(member, group.getInviteCode());
        return group.getId();
    }

    GroupRequests.SendMessage request(String text, String requestId) {
        var request = new GroupRequests.SendMessage();
        request.setContent(text);
        request.setClientRequestId(requestId);
        return request;
    }

    @Test
    void messagesAndFilesCannotBeReadAcrossGroups() {
        String first = groupWithMember();
        ChatGroup other = groups.create(user("outsider"), "另一群");
        Message message = groups.send(first, owner, request("项目内部信息", "one")).getMessage();
        assertThatThrownBy(() -> groups.messages(other.getId(), member.getId(), 0L, null, 100)).isInstanceOf(
            BusinessException.class
        );
        assertThatThrownBy(() -> groups.message(other.getId(), other.getOwnerId(), message.getId())).isInstanceOf(
            BusinessException.class
        );
        assertThat(groups.list(member.getId())).extracting(ChatGroup::getId).containsExactly(first);
    }

    @Test
    void unreadIsPerMemberExcludesOwnMessagesAndNeverMovesBackwards() {
        String groupId = groupWithMember();
        groups.send(groupId, owner, request("第一条", "1"));
        groups.send(groupId, member, request("自己的消息", "2"));
        groups.send(groupId, owner, request("第三条", "3"));
        assertThat(groups.requireMember(groupId, member.getId()).getUnreadCount()).isEqualTo(2);
        groups.markRead(groupId, member.getId(), 2);
        groups.markRead(groupId, member.getId(), 1);
        assertThat(groups.requireMember(groupId, member.getId()).getLastReadSeq()).isEqualTo(2);
        assertThat(groups.requireMember(groupId, member.getId()).getUnreadCount()).isEqualTo(1);
        assertThatThrownBy(() -> groups.markRead(groupId, member.getId(), 100)).isInstanceOf(BusinessException.class);
    }

    @Test
    void retriedMentionCreatesOneMessageAndOneDurableBotTask() {
        String groupId = groupWithMember();
        var request = request("@千言 总结上线安排", "same-request");
        request.setMentionsBot(true);
        SendResult first = groups.send(groupId, owner, request);
        SendResult second = groups.send(groupId, owner, request);
        assertThat(second.getMessage().getId()).isEqualTo(first.getMessage().getId());
        assertThat(second.getTask().getId()).isEqualTo(first.getTask().getId());
        assertThat(groups.messages(groupId, owner.getId(), 0L, null, 100)).hasSize(1);
        assertThat(repository.group(groupId).getNextSeq()).isEqualTo(1);
        request.setContent("不同消息");
        assertThatThrownBy(() -> groups.send(groupId, owner, request)).isInstanceOf(BusinessException.class);
    }

    @Test
    void membershipAndOwnerOperationsAreChecked() {
        String groupId = groupWithMember();
        assertThatThrownBy(() -> groups.removeMember(groupId, owner.getId(), owner.getId())).isInstanceOf(
            BusinessException.class
        );
        assertThatThrownBy(() -> groups.rotateInvite(groupId, member.getId())).isInstanceOf(BusinessException.class);
        groups.transferOwner(groupId, owner.getId(), member.getId());
        groups.removeMember(groupId, owner.getId(), owner.getId());
        assertThatThrownBy(() -> groups.requireMember(groupId, owner.getId())).isInstanceOf(BusinessException.class);
        assertThat(groups.requireMember(groupId, member.getId()).getOwnerId()).isEqualTo(member.getId());
    }

    @Test
    void concurrentMessagesReceiveUniqueOrderedSequences() throws Exception {
        String groupId = groupWithMember();
        var executor = Executors.newFixedThreadPool(4);
        try {
            List<CompletableFuture<Void>> futures = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                int n = i;
                futures.add(
                    CompletableFuture.runAsync(
                        () -> groups.send(groupId, owner, request("消息 " + n, "req-" + n)),
                        executor
                    )
                );
            }
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(
                15,
                java.util.concurrent.TimeUnit.SECONDS
            );
            assertThat(groups.messages(groupId, owner.getId(), 0L, null, 100))
                .extracting(Message::getSeq)
                .containsExactlyElementsOf(java.util.stream.LongStream.rangeClosed(1, 20).boxed().toList());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void summarySnapshotCanReadAllUnreadWithoutChangingTheCursor() {
        String groupId = groupWithMember();
        groups.send(groupId, owner, request("旧消息", "1"));
        long cutoff = groups.requireMember(groupId, member.getId()).getNextSeq();
        groups.send(groupId, owner, request("摘要期间的新消息", "2"));
        assertThat(repository.messagesBetween(groupId, 0, cutoff, 100))
            .extracting(Message::getContent)
            .containsExactly("旧消息");
        assertThat(groups.requireMember(groupId, member.getId()).getLastReadSeq()).isZero();
        assertThat(groups.requireMember(groupId, member.getId()).getUnreadCount()).isEqualTo(2);
    }
}
