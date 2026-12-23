package com.example.submission.leaderboard;

import com.example.common.exception.BusinessException;
import com.example.common.http.ServiceHeaders;
import com.example.common.result.Result;
import com.example.pojo.submission.LeaderboardEvents;
import com.example.submission.service.LeaderboardQueryService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/v1/submissions/leaderboard")
@RequiredArgsConstructor
public class LeaderboardEventsController {
    private final LeaderboardQueryService events;

    @PostMapping("/progress")
    public Result<LeaderboardEvents.Progress> progress(@RequestBody @Valid LeaderboardEvents.Query query,
            @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller) {
        requireContestOwner(caller);
        return Result.success(events.progress(query));
    }

    private static void requireContestOwner(String caller) {
        // The retired caller is retained for an explicit, offline baseline rollback only.
        if (!java.util.Set.of("oj-contest", "oj-core").contains(caller)) throw new BusinessException(403, "LEADERBOARD_ACCESS_DENIED");
    }

    @PostMapping("/replay")
    public Result<LeaderboardEvents.Page> replay(@RequestBody @Valid LeaderboardEvents.Replay query,
            @RequestHeader(ServiceHeaders.INTERNAL_CALLER) String caller) {
        requireContestOwner(caller);
        return Result.success(events.replay(query));
    }
}
