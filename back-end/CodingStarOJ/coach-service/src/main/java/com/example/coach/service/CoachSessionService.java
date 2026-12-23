package com.example.coach.service;

import com.example.common.coach.CoachRunPermission;
import com.example.common.web.auth.CurrentUser;
import com.example.pojo.enums.CoachSessionAction;
import com.example.pojo.vo.CoachSessionAcceptedVO;
import com.example.pojo.vo.CoachSessionEligibilityVO;
import com.example.pojo.vo.CoachSessionVO;

import java.util.UUID;

public interface CoachSessionService {
    CoachSessionEligibilityVO eligibility(CurrentUser user, long submission);
    CoachSessionAcceptedVO create(CurrentUser user, long submission, boolean consent, String requestId, String providerDisclosure);
    CoachSessionVO read(CurrentUser user, String id);
    void predict(CurrentUser user, String id, String candidateId, String prediction);
    CoachSessionAcceptedVO action(CurrentUser user, String id, CoachSessionAction action, String requestId, String candidateId);
    void delete(CurrentUser user, String id);
    CoachRunPermission permission(UUID taskId);
    boolean processOne();
    void maintain();
}
