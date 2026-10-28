package com.example.contest.mapper;

import com.example.problem.mapper.ProblemMapper;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ProblemMapperXmlTests {
    private static final String STATEMENT_ID = ProblemMapper.class.getName() + ".selectPublished";

    @Test
    void publishedQueryOmitsOptionalPredicatesWhenFiltersAreBlank() throws Exception {
        BoundSql boundSql = boundSql(Map.of("keyword", "", "difficulty", ""));

        assertThat(boundSql.getSql())
                .contains("archived = 0", "publication_status = 'PUBLISHED'")
                .doesNotContain("LOCATE", "difficulty =");
    }

    @Test
    void publishedQueryBindsKeywordAndDifficultyThroughDynamicPredicates() throws Exception {
        BoundSql boundSql = boundSql(Map.of("keyword", "sum", "difficulty", "EASY"));

        assertThat(boundSql.getSql())
                .contains("LOCATE(LOWER(?), LOWER(problem_key))")
                .contains("difficulty = ?");
        assertThat(boundSql.getParameterMappings())
                .extracting(mapping -> mapping.getProperty())
                .containsExactly("keyword", "keyword", "difficulty");
    }

    private BoundSql boundSql(Map<String, String> values) throws Exception {
        MybatisConfiguration configuration = new MybatisConfiguration();
        try (InputStream input = Resources.getResourceAsStream("mapper/ProblemMapper.xml")) {
            new XMLMapperBuilder(input, configuration, "mapper/ProblemMapper.xml", configuration.getSqlFragments()).parse();
        }
        MappedStatement statement = configuration.getMappedStatement(STATEMENT_ID);
        return statement.getBoundSql(new HashMap<>(values));
    }
}