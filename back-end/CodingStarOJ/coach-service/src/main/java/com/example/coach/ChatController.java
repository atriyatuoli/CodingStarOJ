package com.example.coach;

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
class ChatController {
    private final CoachChat chat;
    private final CurrentUserAccess access;

    @GetMapping("/preview")
    Result<CoachChat.Preview> preview(@RequestParam String problemKey, @RequestParam(required=false) Long submissionId) {
        return Result.success(chat.preview(access.requireCurrentUser(), problemKey, submissionId));
    }

    @GetMapping
    Result<List<CoachChat.Summary>> list() {
        return Result.success(chat.list(access.requireCurrentUser()));
    }

    @PostMapping
    Result<CoachChat.Summary> create(@RequestBody CoachChat.Create request) {
        return Result.success(chat.create(access.requireCurrentUser(), request));
    }

    @GetMapping("/{id}")
    Result<List<CoachChat.Turn>> read(@PathVariable String id) {
        return Result.success(chat.read(access.requireCurrentUser(), id));
    }

    @GetMapping(value="/{id}/events", produces="text/event-stream")
    SseEmitter progress(@PathVariable String id) {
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
    Result<Void> ask(@PathVariable String id, @RequestBody CoachChat.Ask request) {
        chat.ask(access.requireCurrentUser(), id, request);
        return Result.success();
    }

    @RequireRole
    @DeleteMapping("/{id}")
    Result<Void> delete(@PathVariable String id) {
        chat.delete(access.requireCurrentUser(), id);
        return Result.success();
    }
}
