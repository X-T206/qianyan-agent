package com.shanyangcode.infinitechatagent.controller;

import com.shanyangcode.infinitechatagent.common.BaseResponse;
import com.shanyangcode.infinitechatagent.common.ResultUtils;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.*;
import com.shanyangcode.infinitechatagent.service.GroupAuthService;
import com.shanyangcode.infinitechatagent.service.GroupFileService;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/groups/{groupId}/files")
public class GroupFileController {

    @Resource
    private GroupFileService groupFileService;

    @GetMapping
    public BaseResponse<List<GroupFile>> list(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user
    ) {
        return ResultUtils.success(groupFileService.list(groupId, user.getId()));
    }

    @PostMapping
    public BaseResponse<GroupFile> upload(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user,
        @RequestParam("file") MultipartFile file
    ) {
        return ResultUtils.success(groupFileService.upload(groupId, user, file));
    }

    @PutMapping("/{fileId}")
    public BaseResponse<GroupFile> replace(
        @PathVariable String groupId,
        @PathVariable String fileId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user,
        @RequestParam("file") MultipartFile file
    ) {
        return ResultUtils.success(groupFileService.replace(groupId, user, fileId, file));
    }

    @GetMapping("/search")
    public BaseResponse<List<Source>> search(
        @PathVariable String groupId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user,
        @RequestParam String query
    ) {
        return ResultUtils.success(groupFileService.search(groupId, user.getId(), query));
    }

    @GetMapping("/{fileId}/download")
    public ResponseEntity<FileSystemResource> download(
        @PathVariable String groupId,
        @PathVariable String fileId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user
    ) {
        var file = groupFileService.requireFile(groupId, user.getId(), fileId);
        var path = groupFileService.downloadPath(groupId, user.getId(), fileId);
        return ResponseEntity.ok()
            .header(
                HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(file.getName(), StandardCharsets.UTF_8).build().toString()
            )
            .header(HttpHeaders.CONTENT_TYPE, file.getContentType())
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .header("X-Content-Type-Options", "nosniff")
            .body(new FileSystemResource(path));
    }

    @PostMapping("/{fileId}/retry")
    public BaseResponse<Boolean> retry(
        @PathVariable String groupId,
        @PathVariable String fileId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user
    ) {
        groupFileService.retry(groupId, user.getId(), fileId);
        return ResultUtils.success(true);
    }

    @DeleteMapping("/{fileId}")
    public BaseResponse<Boolean> delete(
        @PathVariable String groupId,
        @PathVariable String fileId,
        @RequestAttribute(GroupAuthService.USER_ATTRIBUTE) User user
    ) {
        groupFileService.delete(groupId, user.getId(), fileId);
        return ResultUtils.success(true);
    }
}
