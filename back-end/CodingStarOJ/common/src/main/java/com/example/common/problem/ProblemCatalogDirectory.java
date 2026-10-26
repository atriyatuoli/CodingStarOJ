package com.example.common.problem;

import com.example.pojo.dto.ProblemPageViewerDTO;
import com.example.pojo.vo.ProblemCatalogEntryVO;
import com.example.pojo.vo.ProblemDetailVO;
import com.example.pojo.vo.ProblemReadinessVO;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import com.example.common.exception.BusinessException;

/** Problem-owned display/readiness boundary. Never returns reference source or hidden tests. */
public interface ProblemCatalogDirectory {
    int BATCH_SIZE = 200;

    ProblemReadinessVO readiness(String problemKey);
    ProblemReadinessVO readinessById(Long problemId);
    /** Current in-process publication gate; distributed reservation replaces it in Ticket 16. */
    ProblemReadinessVO checkForPublication(Long problemId);
    List<ProblemCatalogEntryVO> summaries(Collection<Long> problemIds);

    default Map<Long, ProblemCatalogEntryVO> names(Collection<Long> problemIds) {
        Map<Long, ProblemCatalogEntryVO> result = new LinkedHashMap<>();
        for (var batch : cn.hutool.core.collection.ListUtil.partition(problemIds.stream().distinct().toList(), BATCH_SIZE)) {
            var rows = summaries(batch);
            if (rows == null) throw new BusinessException(503, "PROBLEM_FACTS_UNAVAILABLE");
            for (var row : rows) {
                if (row == null || !batch.contains(row.problemId()) || row.problemKey() == null
                        || row.title() == null || result.putIfAbsent(row.problemId(), row) != null) {
                    throw new BusinessException(503, "PROBLEM_FACTS_UNAVAILABLE");
                }
            }
        }
        return Map.copyOf(result);
    }

    /** Only the contest owner may use this after authorizing membership, window and problem scope. */
    ProblemDetailVO contestPage(String problemKey, ProblemPageViewerDTO viewer);
}
