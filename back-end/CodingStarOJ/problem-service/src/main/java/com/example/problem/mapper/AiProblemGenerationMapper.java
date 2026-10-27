package com.example.problem.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.entity.AiProblemGenerationEntity;
import org.apache.ibatis.annotations.Param;

public interface AiProblemGenerationMapper extends BaseMapper<AiProblemGenerationEntity> {
    AiProblemGenerationEntity lockById(@Param("id") String id);

    /**
     * Atomically claims a queued task. Recovery deliberately does not
     * re-run an expired in-flight task until materialization is idempotent;
     * the affected-row count is the ownership decision: exactly one
     * concurrent worker may get 1.
     */
    int claim(@Param("id") String id,
              @Param("leaseOwner") String leaseOwner,
              @Param("leaseSeconds") int leaseSeconds);

    /** Refreshes a lease only for the current owner and fencing token. */
    int renewLease(@Param("id") String id,
                   @Param("leaseOwner") String leaseOwner,
                   @Param("fencingToken") Long fencingToken,
                   @Param("leaseSeconds") int leaseSeconds);

    /** Fails an orphaned active task and increments the fence before old work can write. */
    int failExpired(@Param("id") String id, @Param("message") String message);

    /** Fails a task that was inserted but could not be submitted to the executor. */
    int failQueued(@Param("id") String id, @Param("message") String message);
}