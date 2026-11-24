package com.shanyangcode.infinitechatagent.controller;

import com.shanyangcode.infinitechatagent.common.BaseResponse;
import com.shanyangcode.infinitechatagent.common.ResultUtils;
import com.shanyangcode.infinitechatagent.model.dto.GroupRequests;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.*;
import com.shanyangcode.infinitechatagent.service.GroupAiService;
import com.shanyangcode.infinitechatagent.service.GroupAuthService;
import com.shanyangcode.infinitechatagent.service.GroupEventHub;
import com.shanyangcode.infinitechatagent.service.GroupService;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/groups")
public class GroupController {

    @Resource
    private GroupService groupService;

    @Resource
    private GroupEventHub groupEventHub;

    @Resource
    private GroupAiService groupAiService;

    @GetMapping
    public BaseResponse<List<ChatGroup>> groups(@RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user) {
        return ResultUtils.success(groupService.list(user.getId()));
    }

    @PostMapping
    public BaseResponse<ChatGroup> create(
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user,
        @RequestBody GroupRequests.Create request
    ) {
        return ResultUtils.success(groupService.create(user, request.getName()));
    }

    @PostMapping("/join")
    public BaseResponse<ChatGroup> join(
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user,
        @RequestBody GroupRequests.Join request
    ) {
        return ResultUtils.success(groupService.join(user, request.getInviteCode()));
    }

    @GetMapping("/{groupId}")
    public BaseResponse<ChatGroup> detail(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user
    ) {
        return ResultUtils.success(groupService.requireMember(groupId, user.getId()));
    }

    @PatchMapping("/{groupId}")
    public BaseResponse<ChatGroup> update(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user,
        @RequestBody GroupRequests.Update request
    ) {
        return ResultUtils.success(groupService.update(groupId, user, request));
    }

    @PostMapping("/{groupId}/invite/rotate")
    public BaseResponse<String> rotate(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user
    ) {
        return ResultUtils.success(groupService.rotateInvite(groupId, user.getId()));
    }

    @PutMapping("/{groupId}/owner")
    public BaseResponse<Boolean> transfer(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user,
        @RequestBody GroupRequests.TransferOwner request
    ) {
        groupService.transferOwner(groupId, user.getId(), request.getUserId());
        return ResultUtils.success(true);
    }

    @GetMapping("/{groupId}/members")
    public BaseResponse<List<Member>> members(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user
    ) {
        return ResultUtils.success(groupService.members(groupId, user.getId()));
    }

    @DeleteMapping("/{groupId}/members/{memberId}")
    public BaseResponse<Boolean> remove(
        @PathVariable String groupId,
        @PathVariable String memberId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user
    ) {
        groupService.removeMember(groupId, user.getId(), memberId);
        return ResultUtils.success(true);
    }

    @GetMapping("/{groupId}/messages")
    public BaseResponse<List<Message>> messages(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user,
        @RequestParam(required = false) Long afterSeq,
        @RequestParam(required = false) Long beforeSeq,
        @RequestParam(defaultValue = "100") int limit
    ) {
        return ResultUtils.success(groupService.messages(groupId, user.getId(), afterSeq, beforeSeq, limit));
    }

    @GetMapping("/{groupId}/messages/{messageId}")
    public BaseResponse<Message> message(
        @PathVariable String groupId,
        @PathVariable String messageId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user
    ) {
        return ResultUtils.success(groupService.message(groupId, user.getId(), messageId));
    }

    @PostMapping("/{groupId}/messages")
    public BaseResponse<SendResult> send(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user,
        @RequestBody GroupRequests.SendMessage request
    ) {
        SendResult result = groupService.send(groupId, user, request);
        groupAiService.dispatch(result.getTask());
        return ResultUtils.success(result);
    }

    @PostMapping("/{groupId}/read")
    public BaseResponse<Boolean> read(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user,
        @RequestBody GroupRequests.Read request
    ) {
        groupService.markRead(groupId, user.getId(), request.getSeq());
        return ResultUtils.success(true);
    }

    @GetMapping(value = "/{groupId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user
    ) {
        groupService.requireMember(groupId, user.getId());
        return groupEventHub.subscribe(groupId, user.getId());
    }
}
