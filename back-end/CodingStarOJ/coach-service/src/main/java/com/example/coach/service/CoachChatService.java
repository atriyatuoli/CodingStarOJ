package com.example.coach.service;

import com.example.common.web.auth.CurrentUser;
import com.example.pojo.dto.CoachChatAskDTO;
import com.example.pojo.dto.CoachChatCreateDTO;
import com.example.pojo.vo.CoachChatPreviewVO;
import com.example.pojo.vo.CoachChatSummaryVO;
import com.example.pojo.vo.CoachChatTurnVO;
import java.util.List;

public interface CoachChatService {
    CoachChatPreviewVO preview(CurrentUser user, String key, Long submission);
    CoachChatSummaryVO create(CurrentUser user, CoachChatCreateDTO request);
    List<CoachChatSummaryVO> list(CurrentUser user);
    List<CoachChatTurnVO> read(CurrentUser user, String id);
    String phase(CurrentUser user, String id);
    void ask(CurrentUser user, String id, CoachChatAskDTO request);
    void delete(CurrentUser user, String id);
    void process();
    void maintain();
}
