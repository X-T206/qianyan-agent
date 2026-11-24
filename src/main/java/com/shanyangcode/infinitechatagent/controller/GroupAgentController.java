package com.shanyangcode.infinitechatagent.controller;

import com.shanyangcode.infinitechatagent.common.BaseResponse;
import com.shanyangcode.infinitechatagent.common.ResultUtils;
import com.shanyangcode.infinitechatagent.model.dto.GroupRequests;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.*;
import com.shanyangcode.infinitechatagent.service.GroupAiService;
import com.shanyangcode.infinitechatagent.service.GroupAuthService;
import com.shanyangcode.infinitechatagent.service.GroupTodoService;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
public class GroupAgentController {

    @Resource
    private GroupAiService groupAiService;

    @Resource
    private GroupTodoService groupTodoService;

    @PostMapping("/groups/{groupId}/summary")
    public BaseResponse<AiTask> summary(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user,
        @RequestBody GroupRequests.AiRange range
    ) {
        return ResultUtils.success(groupAiService.requestRange(groupId, user.getId(), "SUMMARIZE", range));
    }

    @PostMapping("/groups/{groupId}/todo-drafts")
    public BaseResponse<AiTask> extract(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user,
        @RequestBody GroupRequests.AiRange range
    ) {
        return ResultUtils.success(groupAiService.requestRange(groupId, user.getId(), "EXTRACT_TODOS", range));
    }

    @GetMapping("/group-tasks/{taskId}")
    public BaseResponse<AiTask> task(
        @PathVariable String taskId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user
    ) {
        return ResultUtils.success(groupAiService.get(taskId, user.getId()));
    }

    @GetMapping("/groups/{groupId}/tasks")
    public BaseResponse<List<AiTask>> tasks(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user
    ) {
        return ResultUtils.success(groupAiService.list(groupId, user.getId()));
    }

    @PostMapping("/group-tasks/{taskId}/retry")
    public BaseResponse<AiTask> retry(
        @PathVariable String taskId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user
    ) {
        return ResultUtils.success(groupAiService.retry(taskId, user.getId()));
    }

    @GetMapping("/groups/{groupId}/todos")
    public BaseResponse<List<Todo>> todos(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user
    ) {
        return ResultUtils.success(groupTodoService.list(groupId, user.getId()));
    }

    @PostMapping("/groups/{groupId}/todos/confirm")
    public BaseResponse<List<Todo>> confirm(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user,
        @RequestBody GroupRequests.ConfirmTodos request
    ) {
        return ResultUtils.success(groupTodoService.confirm(groupId, user.getId(), request));
    }

    @PatchMapping("/groups/{groupId}/todos/{todoId}")
    public BaseResponse<Todo> update(
        @PathVariable String groupId,
        @PathVariable String todoId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user,
        @RequestBody GroupRequests.UpdateTodo request
    ) {
        return ResultUtils.success(groupTodoService.update(groupId, user.getId(), todoId, request));
    }
}
