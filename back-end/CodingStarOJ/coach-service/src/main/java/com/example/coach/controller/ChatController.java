package com.example.coach.controller;

import com.example.coach.service.CoachChatService;
import com.example.pojo.dto.CoachChatCreateDTO;
import com.example.pojo.dto.CoachChatAskDTO;
import com.example.pojo.vo.CoachChatSummaryVO;
import com.example.pojo.vo.CoachChatPreviewVO;
import com.example.pojo.vo.CoachChatTurnVO;

import com.example.common.result.Result;
import com.example.common.web.auth.CurrentUserAccess;
import com.example.common.web.auth.RequireRole;
import com.example.pojo.enums.UserRole;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/coach/chat")
@RequireRole(UserRole.STUDENT)
@RequiredArgsConstructor
public class ChatController {
    private final CoachChatService chat;
    private final CurrentUserAccess access;

    @GetMapping("/preview")
    public Result<CoachChatPreviewVO> preview(@RequestParam String problemKey, @RequestParam(required=false) Long submissionId) {
        return Result.success(chat.preview(access.requireCurrentUser(), problemKey, submissionId));
    }

    @GetMapping
    public Result<List<CoachChatSummaryVO>> list() {
        return Result.success(chat.list(access.requireCurrentUser()));
    }

    @PostMapping
    public Result<CoachChatSummaryVO> create(@RequestBody CoachChatCreateDTO request) {
        return Result.success(chat.create(access.requireCurrentUser(), request));
    }

    @GetMapping("/{id}")
    public Result<List<CoachChatTurnVO>> read(@PathVariable String id) {
        return Result.success(chat.read(access.requireCurrentUser(), id));
    }

    @GetMapping(value="/{id}/events", produces="text/event-stream")
    public SseEmitter progress(@PathVariable String id) {
        var user = access.requireCurrentUser();
        var initial = chat.phase(user, id);
        var stream = new SseEmitter(5000L);
        Thread.startVirtualThread(() -> {
            try {
                var phase = initial;
                stream.send(phase);
                for (int i = 0; i < 12 && List.of("QUEUED", "RUNNING").contains(phase); i++) {
                    Thread.sleep(250);
                    var next = chat.phase(user, id);
                    if (!phase.equals(next)) stream.send(next);
                    phase = next;
                }
                stream.complete();
            } catch (Exception closed) {
                stream.complete();
            }
        });
        return stream;
    }

    @PostMapping("/{id}")
    public Result<Void> ask(@PathVariable String id, @RequestBody CoachChatAskDTO request) {
        chat.ask(access.requireCurrentUser(), id, request);
        return Result.success();
    }

    @RequireRole
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable String id) {
        chat.delete(access.requireCurrentUser(), id);
        return Result.success();
    }
}
