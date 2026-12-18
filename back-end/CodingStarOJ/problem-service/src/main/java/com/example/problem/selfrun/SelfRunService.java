package com.example.problem.selfrun;

import com.example.common.exception.BusinessException;
import com.example.common.properties.JudgeProperties;
import com.example.common.properties.JudgeServiceProperties;
import com.example.common.web.auth.CurrentUser;
import com.example.common.web.auth.CurrentUserAccess;
import com.example.judge.api.SandboxExecutionService;
import com.example.pojo.entity.ProblemEntity;
import com.example.pojo.vo.ExecutionLimits;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ProblemService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

@Service
public class SelfRunService {
    private final CurrentUserAccess users;
    private final ProblemService problems;
    private final ContestVisibilityService visibility;
    private final SelfRunStore store;
    private final SelfRunWorker worker;
    private final Executor executor;
    private final JudgeProperties limits;
    private final JudgeServiceProperties judge;

    public SelfRunService(CurrentUserAccess users, ProblemService problems, ContestVisibilityService visibility,
                          SelfRunStore store, SelfRunWorker worker, @Qualifier("selfRunExecutor") Executor executor,
                          JudgeProperties limits, JudgeServiceProperties judge) {
        this.users = users;
        this.problems = problems;
        this.visibility = visibility;
        this.store = store;
        this.worker = worker;
        this.executor = executor;
        this.limits = limits;
        this.judge = judge;
    }

    public String create(String problemKey, SelfRunController.Request request) {
        var user = users.requireCurrentUser();
        var problem = requireAvailable(user, problemKey);
        if (request == null || request.requestKey() == null || !request.requestKey().matches("[a-zA-Z0-9_.-]{1,128}")
                || request.language() == null || !problems.supports(problem, request.language())) {
            throw new BusinessException(400, "自测请求标识或语言无效");
        }
        if (request.sourceCode() == null || request.sourceCode().isBlank()
                || request.sourceCode().getBytes(StandardCharsets.UTF_8).length > limits.getMaxSourceBytes()) {
            throw new BusinessException(400, "请提供符合大小限制的源码");
        }
        if (request.stdin() == null || request.stdin().getBytes(StandardCharsets.UTF_8).length > 1_048_576) {
            throw new BusinessException(400, "标准输入最多为 1 MiB");
        }
        if (!SandboxExecutionService.CURRENT_VERSION.equals(judge.getProtocol())
                || problem.getTimeLimitMs() == null || problem.getTimeLimitMs() <= 0
                || problem.getMemoryLimitMb() == null || problem.getMemoryLimitMb() <= 0) {
            throw new BusinessException(503, "自测执行配置暂不可用");
        }
        String proposedId = UUID.randomUUID().toString();
        String canonicalKey = problem.getProblemKey();
        String runId = store.admit(user.userId(), canonicalKey, request.requestKey(), fingerprint(request), proposedId);
        if (proposedId.equals(runId)) {
            var executionLimits = ExecutionLimits.forLanguage(request.language(), problem.getTimeLimitMs(), problem.getMemoryLimitMb());
            try {
                executor.execute(() -> {
                    store.running(user.userId(), canonicalKey, runId);
                    var result = worker.execute(runId, request.language(), request.sourceCode(), request.stdin(),
                            executionLimits.timeLimitMs(), executionLimits.memoryLimitMb());
                    store.finish(user.userId(), canonicalKey, runId, result);
                });
            } catch (RejectedExecutionException busy) {
                store.finish(user.userId(), canonicalKey, runId, SelfRunWorker.status(runId, "BUSY"));
            }
        }
        return runId;
    }

    public SelfRunResult get(String problemKey, String runId) {
        var user = users.requireCurrentUser();
        var problem = requireAvailable(user, problemKey);
        if (runId == null || !runId.matches("[0-9a-f-]{36}")) throw new BusinessException(404, "自测不存在");
        return store.get(user.userId(), problem.getProblemKey(), runId);
    }

    private ProblemEntity requireAvailable(CurrentUser user, String key) {
        var problem = problems.getProblemEntity(key);
        if (Boolean.TRUE.equals(problem.getArchived())) throw new BusinessException(404, "PROBLEM_NOT_FOUND");
        if (!user.isTeacher()) {
            if (!problems.isPublished(problem) || !problems.hasActiveReferenceSolution(problem.getId())) {
                throw new BusinessException(404, "PROBLEM_NOT_FOUND");
            }
            visibility.requireVisibleToStudent(problem);
        }
        return problem;
    }

    private static String fingerprint(SelfRunController.Request request) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (String field : new String[]{request.language().name(), request.sourceCode(), request.stdin()}) {
                byte[] value = field.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(value.length).array());
                digest.update(value);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }
}
