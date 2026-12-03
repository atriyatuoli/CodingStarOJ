package com.example.problem.selfrun;

import com.example.common.exception.BusinessException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;

/** Request receipts, results and the in-flight lease share a Redis hash slot per user. */
@Component
public class SelfRunStore {
    private static final DefaultRedisScript<String> ADMIT = new DefaultRedisScript<>("""
            local receipt = redis.call('GET', KEYS[1])
            if receipt then
                if string.sub(receipt, 1, #ARGV[1]+1) ~= ARGV[1] .. ':' then return '!conflict' end
                return string.sub(receipt, #ARGV[1]+2)
            end
            if redis.call('EXISTS', KEYS[2]) == 1 then return '!busy' end
            redis.call('SET', KEYS[2], ARGV[2], 'PX', ARGV[3])
            redis.call('SET', KEYS[3], ARGV[5], 'PX', ARGV[4])
            redis.call('SET', KEYS[1], ARGV[1] .. ':' .. ARGV[2], 'PX', ARGV[4])
            return ARGV[2]
            """, String.class);
    private static final DefaultRedisScript<Long> UPDATE = new DefaultRedisScript<>("""
            if redis.call('GET', KEYS[1]) ~= ARGV[1] or redis.call('EXISTS', KEYS[2]) == 0 then return 0 end
            redis.call('SET', KEYS[2], ARGV[2], 'KEEPTTL')
            if ARGV[3] == 'done' then redis.call('DEL', KEYS[1]) end
            return 1
            """, Long.class);
    private static final DefaultRedisScript<String> READ = new DefaultRedisScript<>("""
            local result = redis.call('GET', KEYS[2])
            if not result then return '' end
            if redis.call('GET', KEYS[1]) ~= ARGV[1] then
                local status = cjson.decode(result).status
                if status == 'RUNNING' or status == 'QUEUED' then return ARGV[2] end
            end
            return result
            """, String.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final String namespace;
    private final Duration lease;
    private final Duration retention;

    @Autowired
    public SelfRunStore(StringRedisTemplate redis, ObjectMapper json,
                        @Value("${spring.session.data.redis.namespace:codingstar:session:v1}") String namespace,
                        @Value("${self-run.lease-duration:PT8M}") Duration lease,
                        @Value("${self-run.retention:PT20M}") Duration retention) {
        if (lease.toMillis() < 1 || retention.compareTo(lease) <= 0) {
            throw new IllegalArgumentException("Self-run retention must exceed the positive worker lease");
        }
        this.redis = redis;
        this.json = json;
        this.namespace = namespace + ":selfrun:v1:";
        this.lease = lease;
        this.retention = retention;
    }

    public String admit(long userId, String problemKey, String requestKey, String fingerprint, String proposedId) {
        var owner = owner(userId);
        var keys = List.of(owner + "receipt:" + problemKey + ":" + requestKey, owner + "active",
                resultKey(owner, problemKey, proposedId));
        String reply = execute(ADMIT, keys, fingerprint, proposedId, Long.toString(lease.toMillis()),
                Long.toString(retention.toMillis()), pending(proposedId, "QUEUED", ""));
        return switch (reply) {
            case "!conflict" -> throw new BusinessException(409, "同一运行请求的内容已改变");
            case "!busy" -> throw new BusinessException(429, "已有自测正在运行，请稍后重试");
            default -> reply;
        };
    }

    public void running(long userId, String problemKey, String runId) {
        if (execute(UPDATE, keys(userId, problemKey, runId), runId, pending(runId, "RUNNING", ""), "active") == 0) {
            throw new BusinessException(409, "自测执行期限已过");
        }
    }

    public void finish(long userId, String problemKey, String runId, SelfRunResult result) {
        execute(UPDATE, keys(userId, problemKey, runId), runId, json.writeValueAsString(result), "done");
    }

    public SelfRunResult get(long userId, String problemKey, String runId) {
        String value = execute(READ, keys(userId, problemKey, runId), runId,
                pending(runId, "SYSTEM_ERROR", "自测执行已中断，请重新运行"));
        if (value.isEmpty()) throw new BusinessException(404, "自测不存在或结果已过期");
        return json.readValue(value, SelfRunResult.class);
    }

    private String pending(String id, String status, String diagnostics) {
        return json.writeValueAsString(new SelfRunResult(id, status, "", "", diagnostics, null, null));
    }

    private String owner(long userId) {
        return namespace + "{" + userId + "}:";
    }

    private String resultKey(String owner, String problemKey, String runId) {
        return owner + "result:" + problemKey + ":" + runId;
    }

    private List<String> keys(long userId, String problemKey, String runId) {
        String owner = owner(userId);
        return List.of(owner + "active", resultKey(owner, problemKey, runId));
    }

    private <T> T execute(DefaultRedisScript<T> script, List<String> keys, String... args) {
        try {
            T result = redis.execute(script, keys, (Object[]) args);
            if (result != null) return result;
        } catch (DataAccessException exception) {
            throw new BusinessException(503, "自测状态存储暂不可用");
        }
        throw new BusinessException(503, "自测状态存储暂不可用");
    }
}
