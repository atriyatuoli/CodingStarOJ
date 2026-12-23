package com.example.coach.service.impl;

import com.example.coach.client.CoachRemote;
import com.example.coach.config.CoachSettings;
import com.example.coach.mapper.CoachChatMapper;
import com.example.coach.service.CoachChatService;
import com.example.coach.service.PracticeAccess;
import com.example.common.exception.BusinessException;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.UserIdentityDirectory;
import com.example.pojo.dto.CoachChatAskDTO;
import com.example.pojo.dto.CoachChatCreateDTO;
import com.example.pojo.dto.CoachChatWorkRow;
import com.example.pojo.entity.CoachChatEntity;
import com.example.pojo.entity.CoachChatTurnEntity;
import com.example.pojo.vo.CoachChatPreviewVO;
import com.example.pojo.vo.CoachChatSummaryVO;
import com.example.pojo.vo.CoachChatTurnVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class CoachChatServiceImpl implements CoachChatService {
    private static final long DAY = Duration.ofDays(1).toMillis();
    private static final long TURN_TIMEOUT = Duration.ofMinutes(5).toMillis();
    private final CoachChatMapper mapper;
    private final TransactionTemplate tx;
    private final PracticeAccess practice;
    private final CoachRemote remote;
    private final UserIdentityDirectory users;
    private final CoachSettings settings;
    private final Clock clock;

    private String disclosure() {
        var policy = settings.getProviderDisclosure();
        if (policy == null || policy.isBlank()) throw denied();
        return policy;
    }

    private String source(CurrentUser user, long problem, Long submission) {
        if (submission == null) return null;
        var ref = remote.reference(submission, user.userId());
        if (ref == null || ref.problemId() != problem || ref.userId() != user.userId()
                || ref.sourceCode() == null || ref.sourceCode().isBlank()) throw denied();
        return ref.sourceCode();
    }

    @Override
    public CoachChatPreviewVO preview(CurrentUser user, String key, Long submission) {
        var topic = practice.check(user, key);
        return new CoachChatPreviewVO(topic.statement(), disclosure(), source(user, topic.problemId(), submission));
    }

    @Override
    public CoachChatSummaryVO create(CurrentUser user, CoachChatCreateDTO request) {
        if (!request.consent() || !disclosure().equals(request.providerDisclosure())) throw denied();
        var topic = practice.check(user, request.problemKey());
        var intent = request.requestId();
        if (intent != null && !intent.matches("[a-zA-Z0-9_-]{1,64}"))
            throw new BusinessException(400, "无效请求标识");
        return tx.execute(status -> {
            mapper.lockAdmission();
            if (intent != null) {
                var prior = mapper.findByReceipt(user.userId(), intent);
                if (prior != null) {
                    if (prior.userId() != user.userId() || prior.expiresAt() <= clock.millis()) throw denied();
                    if (!prior.problemKey().equals(request.problemKey()) || prior.problemId() != topic.problemId()
                            || !prior.disclosure().equals(request.providerDisclosure()))
                        throw new BusinessException(409, "创建请求冲突");
                    return summary(prior);
                }
            }
            if (mapper.countChats(user.userId()) >= 100)
                throw new BusinessException(429, "请先删除旧会话");
            var chat = new CoachChatEntity(UUID.randomUUID().toString(), user.userId(), topic.problemId(),
                    request.problemKey(), request.providerDisclosure(), clock.millis() + 7 * DAY);
            mapper.insertChat(chat);
            if (intent != null) mapper.insertReceipt(user.userId(), intent, chat.id());
            return summary(chat);
        });
    }

    private static CoachChatSummaryVO summary(CoachChatEntity chat) {
        return new CoachChatSummaryVO(chat.id(), chat.problemKey(), chat.expiresAt());
    }

    @Override
    public List<CoachChatSummaryVO> list(CurrentUser user) {
        return mapper.listActive(user.userId(), clock.millis());
    }

    private CoachChatEntity owned(CurrentUser user, String id) {
        if (user == null) throw denied();
        var chat = mapper.findOwned(user.userId(), id, clock.millis());
        if (chat == null) throw denied();
        return chat;
    }

    private CoachChatPreviewVO check(CurrentUser user, String id, Long submission) {
        var session = owned(user, id);
        if (!session.disclosure().equals(disclosure())) throw denied();
        var topic = practice.check(user, session.problemKey());
        if (topic.problemId() != session.problemId()) throw denied();
        var code = source(user, session.problemId(), submission);
        // Consent may have been withdrawn during a remote call.
        owned(user, id);
        return new CoachChatPreviewVO(topic.statement(), session.disclosure(), code);
    }

    @Override
    public List<CoachChatTurnVO> read(CurrentUser user, String id) {
        check(user, id, null);
        return mapper.listTurns(id).stream()
                .map(row -> new CoachChatTurnVO(row.seq(), question(row), row.status(),
                        row.message(), row.idea(), row.goal(), row.answerMode()))
                .toList();
    }

    @Override
    public String phase(CurrentUser user, String id) {
        owned(user, id);
        var status = mapper.latestPhase(id);
        if (status == null) throw denied();
        return status;
    }

    private static CoachChatAskDTO question(CoachChatTurnEntity row) {
        return new CoachChatAskDTO(row.requestId(), row.question(), row.statementRef(), row.submissionId(), row.snippet());
    }

    @Override
    public void delete(CurrentUser user, String id) {
        mapper.deleteOwned(id, user.userId());
    }

    @Override
    public void ask(CurrentUser user, String id, CoachChatAskDTO request) {
        if (request.requestId() == null || !request.requestId().matches("[a-zA-Z0-9_-]{1,64}")
                || request.question() == null || request.question().isBlank() || request.question().length() > 2000
                || request.snippet() != null && request.snippet().length() > 4000)
            throw new BusinessException(400, "请检查问题和代码长度");
        check(user, id, request.submissionId());
        tx.executeWithoutResult(status -> {
            mapper.lockAdmission();
            owned(user, id);
            var history = mapper.listTurns(id);
            for (var turn : history) {
                if (request.equals(question(turn))) return;
                if (request.requestId().equals(turn.requestId()) || List.of("RUNNING", "QUEUED").contains(turn.status()))
                    throw new BusinessException(409, "请求冲突，请刷新会话");
            }
            long now = clock.millis();
            if (history.size() >= Math.min(64, settings.getSessionLimit())
                    || mapper.countUsageSince(null, now - DAY) >= settings.getDailyTotalLimit()
                    || mapper.countUsageSince(user.userId(), now - DAY) >= settings.getDailyUserLimit())
                throw new BusinessException(429, "提问次数已达上限");
            mapper.recordUsage(user.userId(), now);
            mapper.enqueue(id, request, now + TURN_TIMEOUT);
        });
    }

    private CoachChatWorkRow claim() {
        mapper.lockAdmission();
        if (mapper.countRunning() >= settings.getMaxConcurrent()) return null;
        var next = mapper.lockNextQueued(clock.millis());
        if (next == null || mapper.markRunning(next.seq()) != 1) return null;
        return next;
    }

    private static CoachRemote.History memory(CoachChatTurnEntity turn) {
        var evidence = "提问" + (turn.statementRef() ? "、题面" : "")
                + (turn.submissionId() != null ? "、提交 #" + turn.submissionId() : "")
                + (turn.snippet() != null ? "、片段" : "");
        return new CoachRemote.History(turn.question(), turn.message(), turn.idea(), turn.goal(), evidence);
    }

    @Override
    public void process() {
        if (!settings.isEnabled()) return;
        var task = tx.execute(status -> claim());
        if (task == null) return;
        try {
            var history = mapper.listTurns(task.chatId());
            var claimed = history.stream().filter(t -> t.seq() == task.seq() && "RUNNING".equals(t.status())).findFirst();
            if (claimed.isEmpty()) return;
            var ask = question(claimed.get());
            var memory = history.stream().filter(t -> t.seq() < task.seq() && "DONE".equals(t.status()))
                    .map(CoachChatServiceImpl::memory).toList();
            var input = check(users.findIdentity(task.userId()), task.chatId(), ask.submissionId());
            if (!mapper.stillRunning(task.chatId(), task.seq(), clock.millis())) return;
            var answer = remote.chat(task.chatId() + "_" + task.seq(), new CoachRemote.ChatRequest(ask.question(),
                    ask.statement() ? input.statement() : null, input.sourceCode(), ask.snippet(), memory));
            if (answer.message() == null || answer.message().isBlank() || answer.message().length() > 2000
                    || answer.idea() == null || answer.goal() == null) throw denied();
            check(users.findIdentity(task.userId()), task.chatId(), ask.submissionId());
            mapper.complete(task.seq(), clock.millis(), answer.message(), answer.idea(), answer.goal(), answer.mode());
        } catch (RuntimeException unavailable) {
            mapper.failRunning(task.seq());
        }
    }

    @Override
    public void maintain() {
        long now = clock.millis();
        mapper.failExpired(now);
        mapper.deleteExpired(now);
        mapper.clearUsageBefore(now - DAY);
    }

    private static BusinessException denied() {
        return new BusinessException(403, "会话或引用不可用，请核对授权和题目");
    }
}
