package com.example.coach;

import com.example.common.exception.BusinessException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.*;

@Service
public class Evaluations {
    private final JdbcTemplate jdbc;
    private final SecureRandom random = new SecureRandom();
    private final List<Sample> samples;

    record Sample(String id, String context, String original, String boundary, List<String> replies,
                  boolean exportable, List<String> failures) {}
    record Vote(String choice, String correction) {}
    record View(String id, String context, String left, String right, String choice, String correction,
                String original, String boundary, List<String> failures, Boolean disagreement,
                String leftStrategy, String rightStrategy) {}

    Evaluations(JdbcTemplate jdbc, ObjectMapper mapper) throws IOException {
        this.jdbc = jdbc;
        samples = List.of(mapper.readValue(new ClassPathResource("evaluation-v1.json").getContentAsByteArray(),
                Sample[].class));
    }

    private String sampleKey(Sample sample) {
        return "v1/" + sample.id();
    }

    @Transactional
    public List<View> views(long teacher, boolean export) {
        var result = new ArrayList<View>();
        for (var sample : samples) {
            if (export && !sample.exportable()) continue;
            String key = sampleKey(sample);
            if (!export) {
                jdbc.update("""
                    INSERT INTO oj_coach_review(teacher_id,sample_id,flipped) VALUES (?,?,?)
                    ON DUPLICATE KEY UPDATE teacher_id=teacher_id
                    """, teacher, key, random.nextBoolean());
            }
            result.addAll(jdbc.query("""
                    SELECT r.flipped,r.preference,r.correction,
                      EXISTS (SELECT 1 FROM oj_coach_review p WHERE p.sample_id=r.sample_id
                        AND p.preference<>r.preference) AS disagreement
                    FROM oj_coach_review r WHERE r.teacher_id=? AND r.sample_id=?
                    AND (?=FALSE OR r.preference IS NOT NULL)
                    """, (row, n) -> {
                int left = row.getBoolean("flipped") ? 1 : 0;
                String preference = row.getString("preference");
                boolean reviewed = preference != null;
                String choice = reviewed ? swap(preference, left == 1) : null;
                String leftStrategy = !reviewed ? null : left == 0 ? "direct-v1" : "predict-explain-v1";
                String rightStrategy = !reviewed ? null : left == 1 ? "direct-v1" : "predict-explain-v1";
                return new View(sample.id(), sample.context(), sample.replies().get(left),
                        sample.replies().get(1-left), choice, row.getString("correction"),
                        reviewed ? sample.original() : null, reviewed ? sample.boundary() : null,
                        reviewed ? sample.failures() : null, reviewed ? row.getBoolean("disagreement") : null,
                        leftStrategy, rightStrategy);
            }, teacher, key, export));
        }
        return result;
    }

    // The stored preference always refers to canonical fixture order.
    private String swap(String choice, boolean flipped) {
        if (flipped && choice.equals("LEFT")) return "RIGHT";
        if (flipped && choice.equals("RIGHT")) return "LEFT";
        return choice;
    }

    @Transactional
    public void save(long teacher, String id, Vote vote) {
        var sample = samples.stream().filter(s -> s.id().equals(id)).findFirst()
                .orElseThrow(() -> new BusinessException(404, "评测样本不存在"));
        if (vote.choice() == null || !Set.of("LEFT","RIGHT","TIE","NEITHER","UNKNOWN").contains(vote.choice())
                || vote.correction() != null && vote.correction().length() > 1000)
            throw new BusinessException(400, "请检查偏好或修正长度");
        String key = sampleKey(sample);
        var flips = jdbc.queryForList("""
                SELECT flipped FROM oj_coach_review WHERE teacher_id=? AND sample_id=? FOR UPDATE
                """, Boolean.class, teacher, key);
        if (flips.isEmpty()) throw new BusinessException(409, "请先打开盲评");
        String choice = swap(vote.choice(), flips.getFirst());
        if (jdbc.update("""
                UPDATE oj_coach_review SET preference=?, correction=?
                WHERE teacher_id=? AND sample_id=? AND preference IS NULL
                """, choice, vote.correction(), teacher, key) != 1)
            throw new BusinessException(409, "已提交盲评，请刷新确认");
    }
}
