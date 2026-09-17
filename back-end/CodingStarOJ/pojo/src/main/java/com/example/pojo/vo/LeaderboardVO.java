package com.example.pojo.vo;

import com.example.pojo.enums.ContestPhase;
import com.example.pojo.enums.ContestScoringMode;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
public class LeaderboardVO {
    private Long contestId;
    private String contestTitle;
    private ContestScoringMode scoringMode;
    private ContestPhase phase;
    private LocalDateTime startAt;
    private LocalDateTime endAt;
    private int page;
    private int pageSize;
    private int totalParticipants;
    private int totalPages;
    /**
     * True once every in-window, non-trial submission of an ENDED contest has left
     * QUEUED/COMPILING/RUNNING and PENDING. Always false for a contest that is still RUNNING.
     */
    private boolean stable;
    /** FULL when problem identities may be exposed; PLACEHOLDER otherwise. */
    private String matrixKind;
    private List<LeaderboardProblemVO> problems = new ArrayList<>();
    private List<LeaderboardEntryVO> entries = new ArrayList<>();
}