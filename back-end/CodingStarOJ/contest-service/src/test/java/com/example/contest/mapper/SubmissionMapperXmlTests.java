package com.example.contest.mapper;

import com.example.submission.mapper.SubmissionMapper;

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

/**
 * “我的提交”列表的 SQL 形状。服务层测试用 Mockito 固定了 Mapper 的返回值，
 * 证明不了真正发出去的语句，这里用真实的 MyBatis 解析结果来钉住三点：
 * 过滤条件恒定包含 user_id、动态条件只用 #{...} 绑定、排序稳定。
 */
class SubmissionMapperXmlTests {
    private static final String COUNT_STATEMENT = SubmissionMapper.class.getName() + ".countMine";
    private static final String PAGE_STATEMENT = SubmissionMapper.class.getName() + ".selectMinePage";

    @Test
    void countAlwaysFiltersByUserEvenWithoutAnyOptionalFilter() {
        BoundSql boundSql = boundSql(COUNT_STATEMENT, filters(10L, null, null, null));

        assertThat(boundSql.getSql())
                .contains("user_id = ?")
                .doesNotContain("problem_key =", "language =", "verdict =");
        assertThat(parameterValues(boundSql)).containsExactly(10L);
    }

    @Test
    void everyOptionalFilterIsBoundAsAPlaceholderNotInlinedText() {
        BoundSql boundSql = boundSql(PAGE_STATEMENT, filters(10L));
        assertThat(boundSql.getSql())
                .contains("user_id = ?", "problem_key = ?", "language = ?", "verdict = ?")
                .doesNotContain("'a-plus-b'", "CPP17", "ACCEPTED");
        assertThat(parameterValues(boundSql)).containsExactly(10L, "a-plus-b", "CPP17", "ACCEPTED", 20, 0L);
    }

    /** 带引号的题目编号只是绑定值：它不进入 SQL 文本，改不了语句含义。 */
    @Test
    void quotedProblemKeyStaysAPlainBoundValue() {
        Map<String, Object> values = filters(10L, "x' OR '1'='1", null, null);

        BoundSql boundSql = boundSql(PAGE_STATEMENT, values);

        assertThat(boundSql.getSql()).doesNotContain("OR '1'='1").doesNotContain("x'");
        assertThat(parameterValues(boundSql)).contains("x' OR '1'='1");
    }

    /** 排序必须带上 id 兜底，同一提交时间下翻页才不会重复或漏行。 */
    @Test
    void pageOrdersByCreatedAtThenIdDescending() {
        BoundSql boundSql = boundSql(PAGE_STATEMENT, filters(10L));

        assertThat(boundSql.getSql()).contains("ORDER BY created_at DESC, id DESC");
        assertThat(boundSql.getSql()).contains("LIMIT ? OFFSET ?");
    }

    /** 摘要列表不读取源码、编译输出与运行输出。 */
    @Test
    void pageSelectsOnlySummaryColumns() {
        BoundSql boundSql = boundSql(PAGE_STATEMENT, filters(10L));

        assertThat(boundSql.getSql())
                .contains("problem_key AS problemId", "created_at AS createdAt")
                .doesNotContain("source_code", "compile_output", "runtime_message");
    }

    /** count 与 page 必须使用同一段 where 片段，否则 total 会和实际行数矛盾。 */
    @Test
    void countAndPageShareTheSamePredicateFragment() {
        String countSql = boundSql(COUNT_STATEMENT, filters(7L)).getSql();
        String pageSql = boundSql(PAGE_STATEMENT, filters(7L)).getSql();
        String countWhere = countSql.substring(countSql.indexOf("WHERE"));
        String pageWhere = pageSql.substring(pageSql.indexOf("WHERE"), pageSql.indexOf("ORDER BY"));

        assertThat(pageWhere.trim()).isEqualTo(countWhere.trim());
    }

    private Map<String, Object> filters(Long userId) {
        return filters(userId, "a-plus-b", "CPP17", "ACCEPTED");
    }

    private Map<String, Object> filters(Long userId, String problemKey, String language, String verdict) {
        Map<String, Object> values = new HashMap<>();
        values.put("userId", userId);
        values.put("problemKey", problemKey);
        values.put("language", language);
        values.put("verdict", verdict);
        values.put("limit", 20);
        values.put("offset", 0L);
        return values;
    }

    private java.util.List<Object> parameterValues(BoundSql boundSql) {
        return boundSql.getParameterMappings().stream()
                .map(mapping -> boundSql.getAdditionalParameter(mapping.getProperty()) == null
                        ? ((Map<?, ?>) boundSql.getParameterObject()).get(mapping.getProperty())
                        : boundSql.getAdditionalParameter(mapping.getProperty()))
                .toList();
    }

    private BoundSql boundSql(String statementId, Map<String, Object> values) {
        try {
            MybatisConfiguration configuration = new MybatisConfiguration();
            try (InputStream input = Resources.getResourceAsStream("mapper/SubmissionMapper.xml")) {
                new XMLMapperBuilder(input, configuration, "mapper/SubmissionMapper.xml", configuration.getSqlFragments()).parse();
            }
            MappedStatement statement = configuration.getMappedStatement(statementId);
            return statement.getBoundSql(values);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
