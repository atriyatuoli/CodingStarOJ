package com.example.problem.controller;

import com.example.common.auth.SessionIdentity;
import com.example.common.exception.BusinessException;
import com.example.common.web.auth.AuthContext;
import com.example.common.web.auth.RequireRole;
import com.example.pojo.enums.UserRole;
import com.example.problem.service.ProblemStageStreamService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.session.SessionRepository;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

@RestController
@RequiredArgsConstructor
@RequireRole(UserRole.TEACHER)
public class ProblemStageStreamController {
    private final ProblemStageStreamService stages;
    private final ObjectProvider<SessionRepository<?>> repositories;

    // EventSource accepts only text/event-stream. Before a stream is established,
    // explicitly select JSON so MVC preserves the authorization error's HTTP status.
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<com.example.common.result.Result<Void>> rejected(BusinessException error) {
        return ResponseEntity.status(error.getCode()).contentType(MediaType.APPLICATION_JSON)
                .header("Cache-Control", "no-store")
                .body(com.example.common.result.Result.fail(error.getCode(), error.getMessage()));
    }

    @GetMapping("/api/admin/problem-generations/{id}/events")
    public ResponseEntity<SseEmitter> events(@PathVariable String id,
            @RequestHeader(value = "Last-Event-ID", required = false) String last,
            @RequestParam(defaultValue = "0") String after, HttpServletRequest request) {
        var user = AuthContext.current();
        var session = request.getSession(false);
        if (user == null || session == null) throw new BusinessException(401, "Login required");
        if (!user.isTeacher()) throw new BusinessException(403, "Teacher role required");
        stages.requireOwner(id, user.userId());
        String cursor = last == null ? after : last;
        int offset = cursor.matches("[0-9]{1,9}") ? Integer.parseInt(cursor) : -1;
        var emitter = new SseEmitter(60000L);
        var closed = new AtomicBoolean();
        emitter.onCompletion(() -> closed.set(true));
        emitter.onTimeout(() -> closed.set(true));
        emitter.onError(error -> closed.set(true));
        Thread.startVirtualThread(() -> stream(emitter, closed, session, user.userId(), id, offset));
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM)
                .header("Cache-Control", "private, no-store, no-transform")
                .header("X-Accel-Buffering", "no").body(emitter);
    }

    private boolean validSession(HttpSession original, long owner) {
        var repository = repositories.getIfAvailable();
        if (repository == null) return Long.valueOf(owner).equals(SessionIdentity.readUserId(original));
        var current = repository.findById(original.getId());
        return current != null && !current.isExpired()
                && "1".equals(current.getAttribute(SessionIdentity.VERSION_ATTRIBUTE))
                && Long.toString(owner).equals(current.getAttribute(SessionIdentity.USER_ID_ATTRIBUTE));
    }

    private void stream(SseEmitter out, AtomicBoolean closed, HttpSession session, long owner, String id, int cursor) {
        try {
            out.send(SseEmitter.event().comment("connected").reconnectTime(1500));
            ProblemStageStreamService.State previous = null;
            for (int tick = 0; tick < 45 && !closed.get(); tick++) {
                var snapshot = validSession(session, owner) ? stages.poll(id, owner, previous, cursor) : null;
                if (snapshot == null || (snapshot.changed() && !validSession(session, owner))) {
                    out.send(SseEmitter.event().name("revoked").data("denied"));
                    return;
                }
                if (snapshot.changed()) {
                    var state = snapshot.state();
                    var rows = snapshot.stages();
                    out.send(SseEmitter.event().name("state").data(state, MediaType.APPLICATION_JSON));
                    previous = state;
                    if (cursor < 0 || cursor > rows.size()) {
                        cursor = rows.size();
                        out.send(SseEmitter.event().id(Integer.toString(cursor)).name("snapshot")
                                .data(rows, MediaType.APPLICATION_JSON));
                    }
                    while (cursor < rows.size()) {
                        var row = rows.get(cursor++);
                        out.send(SseEmitter.event().id(Integer.toString(row.sequence())).name("stage")
                                .data(row, MediaType.APPLICATION_JSON));
                    }
                    if (snapshot.terminal()) {
                        out.send(SseEmitter.event().name("terminal").data(state.status()));
                        return;
                    }
                }
                if (tick % 10 == 9) out.send(SseEmitter.event().name("heartbeat").data("ok"));
                Thread.sleep(1000);
            }
            if (!closed.get()) out.send(SseEmitter.event().name("renew").data("reconnect"));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | IllegalStateException disconnected) {
            // A disconnected client can reconnect from the last delivered sequence.
        } catch (RuntimeException unavailable) {
            // Fail closed when either session validation or the task store is unavailable.
            closed.set(true);
            out.completeWithError(unavailable);
        } finally {
            if (!closed.get()) out.complete();
        }
    }
}
