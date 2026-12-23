package com.example.submission.dispatch;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.example.common.properties.JudgeProperties;
import com.example.submission.mapper.JudgeTaskMapper;
import com.example.submission.mapper.SubmissionCaseMapper;
import com.example.submission.mapper.SubmissionMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.sql.DataSource;

/** Real transactions/mappers; reuse production CREATE TABLE statements in H2's MySQL mode. */
public class DispatchTestStore implements AutoCloseable {
    public final JdbcTemplate jdbc;
    public final SubmissionMapper submissions;
    public final SubmissionCaseMapper cases;
    public final JudgeTaskMapper tasks;
    public final com.example.submission.leaderboard.LeaderboardEventStore leaderboard;
    public final com.example.submission.mapper.LeaderboardEventMapper leaderboardEvents;
    public final com.example.submission.mapper.SubmissionEvaluationChangeMapper evaluationChanges;
    private final SqlSessionTemplate session;
    private final TransactionTemplate transactions;
    private final boolean h2;

    public DispatchTestStore() throws Exception {
        this(h2(), true);
    }

    private static DataSource h2() {
        var data = new JdbcDataSource();
        data.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        return data;
    }

    public DispatchTestStore(DataSource data, boolean initializeH2) throws Exception {
        h2 = initializeH2;
        jdbc = new JdbcTemplate(data);
        if (initializeH2) initializeSchema();
        var configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(SubmissionMapper.class);
        configuration.addMapper(SubmissionCaseMapper.class);
        configuration.addMapper(JudgeTaskMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(data);
        factory.setConfiguration(configuration);
        factory.setMapperLocations(new PathMatchingResourcePatternResolver().getResources("classpath*:mapper/{Submission,JudgeTask,SubmissionFacts,LeaderboardEvent,SubmissionEvaluationChange}Mapper.xml"));
        factory.afterPropertiesSet();
        session = new SqlSessionTemplate(factory.getObject());
        submissions = session.getMapper(SubmissionMapper.class);
        cases = session.getMapper(SubmissionCaseMapper.class);
        tasks = session.getMapper(JudgeTaskMapper.class);
        leaderboardEvents = session.getMapper(com.example.submission.mapper.LeaderboardEventMapper.class);
        evaluationChanges = session.getMapper(com.example.submission.mapper.SubmissionEvaluationChangeMapper.class);
        leaderboard = new com.example.submission.leaderboard.LeaderboardEventStore(leaderboardEvents, Clock.systemUTC());
        transactions = new TransactionTemplate(new DataSourceTransactionManager(data));
    }

    private void initializeSchema() throws Exception {
        String schema = new ClassPathResource("schema.sql").getContentAsString(StandardCharsets.UTF_8);
        var matcher = Pattern.compile("CREATE TABLE IF NOT EXISTS (oj_\\w+) \\(.*?\\) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;", Pattern.DOTALL).matcher(schema);
        while (matcher.find()) {
            if (java.util.Set.of("oj_submission", "oj_submission_case", "oj_submission_admission", "oj_judge_task",
                    "oj_judge_execution_audit", "oj_submission_result_outbox").contains(matcher.group(1))) {
                jdbc.execute(matcher.group().replace(" CHARACTER SET ascii COLLATE ascii_bin", "")
                        .replace("ENGINE=InnoDB DEFAULT CHARSET=utf8mb4", ""));
            }
        }
        jdbc.update("INSERT INTO oj_submission_admission (id) VALUES (1)");
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new ClassPathResource("evaluation-change-schema.sql"),new ClassPathResource("leaderboard-events-schema.sql")).execute(jdbc.getDataSource());
    }

    public TransactionTemplate transactions() { return new TransactionTemplate(transactions.getTransactionManager()); }

    public SubmissionDispatchStore store(JudgeProperties judge, JudgeDispatchProperties properties) {
        var changes=new com.example.submission.service.SubmissionEvaluationChanges(evaluationChanges,transactions.getTransactionManager(),
                org.mockito.Mockito.mock(com.example.common.problem.ProblemEvaluationDirectory.class),tasks,properties,
                new tools.jackson.databind.json.JsonMapper(),leaderboard);
        return new SubmissionDispatchStore(submissions, tasks, judge, properties, transactions,changes,leaderboard);
    }

    public JudgeExecutionStore executions(JudgeExecutionProperties properties) {
        return new JudgeExecutionStore(tasks, submissions, cases, properties, transactions,
                store(new JudgeProperties(),new JudgeDispatchProperties()),leaderboard);
    }

    /** Adapt old service unit fixtures while exercising the real transaction callback. */
    public static SubmissionDispatchStore fixture(SubmissionMapper submissions) {
        var tasks = org.mockito.Mockito.mock(JudgeTaskMapper.class);
        org.mockito.Mockito.when(tasks.insertPending(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong())).thenReturn(1);
        return new SubmissionDispatchStore(submissions, tasks, new JudgeProperties(), new JudgeDispatchProperties(),
                new TransactionTemplate(org.mockito.Mockito.mock(PlatformTransactionManager.class)),
                org.mockito.Mockito.mock(com.example.submission.service.SubmissionEvaluationChanges.class),
                org.mockito.Mockito.mock(com.example.submission.leaderboard.LeaderboardEventStore.class));
    }

    @Override
    public void close() {
        if (h2) jdbc.execute("DROP ALL OBJECTS");
        // Spring owns each transaction-bound SqlSession; SqlSessionTemplate.close is unsupported.
    }
}
