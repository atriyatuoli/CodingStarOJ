package com.example.problem.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.entity.KnowledgeTagEntity;
import com.example.pojo.vo.ManagedProblemTagVO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface KnowledgeTagMapper extends BaseMapper<KnowledgeTagEntity> {
    record CategoryCount(String category, long amount) {}

    String FILTER = """
            WHERE category != '@ROOT'
            <if test="active != null">AND active = #{active}</if>
            <if test="keyword != ''">
              AND (LOCATE(LOWER(#{keyword}), LOWER(display_name)) > 0
                OR LOCATE(LOWER(#{keyword}), LOWER(code)) > 0)
            </if>
            """;

    @Select("<script>SELECT category, COUNT(*) AS amount FROM oj_knowledge_tag " + FILTER
            + " GROUP BY category ORDER BY category</script>")
    List<CategoryCount> categoryCounts(@Param("keyword") String keyword, @Param("active") Boolean active);

    @Select("""
            <script>
            SELECT t.code, t.display_name, t.category, t.active,
                   (SELECT COUNT(*) FROM oj_problem_tag p WHERE p.tag_code = t.code) AS problem_count
            FROM (
                SELECT code, display_name, category, active FROM oj_knowledge_tag
            """ + FILTER + """
                <if test="category != ''">AND category = #{category}</if>
                ORDER BY category, active, display_name, code LIMIT #{size} OFFSET #{offset}
            ) t
            ORDER BY t.category, t.active, t.display_name, t.code
            </script>
            """)
    List<ManagedProblemTagVO> listManaged(@Param("keyword") String keyword, @Param("active") Boolean active,
            @Param("category") String category, @Param("size") int size, @Param("offset") long offset);

    @Select("SELECT display_name FROM oj_knowledge_tag WHERE category = '@ROOT' ORDER BY created_at, code")
    List<String> customCategories();

    @Select("SELECT code FROM oj_knowledge_tag WHERE code = #{code} AND category <> '@ROOT' FOR UPDATE")
    String lockCode(@Param("code") String code);

    @Select("SELECT COUNT(*) FROM oj_problem_tag WHERE tag_code = #{code}")
    long countProblems(@Param("code") String code);

    @Select("""
            SELECT id FROM oj_ai_problem_generation
            WHERE LOCATE(CONCAT(',', #{code}, ','), CONCAT(',', tag_codes, ',')) > 0
            LIMIT 1
            """)
    String findReferencingTask(@Param("code") String code);

    List<KnowledgeTagEntity> lockByCodes(@Param("codes") List<String> codes);
}
