package com.example.contest.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.entity.ContestEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface ContestMapper extends BaseMapper<ContestEntity> {
    List<Long> nextPublishedIds(@Param("cursor") long cursor);

    /**
     * Locks the contest row for the current transaction. Used when publishing so two
     * concurrent publishes cannot both pass the overlap check for the same problem.
     */
    Long lockById(@Param("id") Long id);

    /**
     * Compare-and-set for the only mutable field of a published contest window. The write only
     * lands while the stored end_at still equals the value that was read, so a contest that
     * reached ENDED between the read and the write cannot be resurrected.
     *
     * @return 1 when the old end_at still matched, 0 when another writer or the clock won
     */
    int updateMutableFieldsIfEndAtUnchanged(@Param("id") Long id,
                                           @Param("oldEndAt") java.time.LocalDateTime oldEndAt,
                                           @Param("newEndAt") java.time.LocalDateTime newEndAt,
                                           @Param("title") String title,
                                           @Param("description") String description,
                                           @Param("registrationStartAt") java.time.LocalDateTime registrationStartAt,
                                           @Param("registrationEndAt") java.time.LocalDateTime registrationEndAt,
                                           @Param("freezeAt") java.time.LocalDateTime freezeAt,
                                           @Param("updatedAt") java.time.LocalDateTime updatedAt,
                                           @Param("now") java.time.LocalDateTime now);

}
