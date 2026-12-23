package com.example.coach.mapper;

import com.example.pojo.dto.CoachChatAskDTO;
import com.example.pojo.dto.CoachChatWorkRow;
import com.example.pojo.entity.CoachChatEntity;
import com.example.pojo.entity.CoachChatTurnEntity;
import com.example.pojo.vo.CoachChatSummaryVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import java.util.List;

@Mapper
public interface CoachChatMapper {
    int lockAdmission();
    CoachChatEntity findByReceipt(@Param("userId") long userId, @Param("requestId") String requestId);
    CoachChatEntity findOwned(@Param("userId") long userId, @Param("id") String id, @Param("now") long now);
    List<CoachChatSummaryVO> listActive(@Param("userId") long userId, @Param("now") long now);
    long countChats(long userId);
    void insertChat(CoachChatEntity chat);
    void insertReceipt(@Param("userId") long userId, @Param("requestId") String requestId, @Param("id") String id);
    void deleteOwned(@Param("id") String id, @Param("userId") long userId);

    String latestPhase(String chatId);
    List<CoachChatTurnEntity> listTurns(String chatId);
    long countUsageSince(@Param("userId") Long userId, @Param("since") long since);
    void recordUsage(@Param("userId") long userId, @Param("now") long now);
    void enqueue(@Param("chatId") String chatId, @Param("ask") CoachChatAskDTO ask, @Param("deadline") long deadline);

    long countRunning();
    CoachChatWorkRow lockNextQueued(long now);
    int markRunning(long seq);
    boolean stillRunning(@Param("chatId") String chatId, @Param("seq") long seq, @Param("now") long now);
    int complete(@Param("seq") long seq, @Param("now") long now, @Param("message") String message,
                 @Param("idea") String idea, @Param("goal") String goal, @Param("mode") String mode);
    void failRunning(long seq);
    void failExpired(long now);
    void deleteExpired(long now);
    void clearUsageBefore(long cutoff);
}
