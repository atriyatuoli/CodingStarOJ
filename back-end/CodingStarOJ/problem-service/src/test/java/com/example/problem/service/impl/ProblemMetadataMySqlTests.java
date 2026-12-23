package com.example.problem.service.impl;

import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.example.common.exception.BusinessException;
import com.example.pojo.dto.ProblemMetadataDTO;
import com.example.problem.mapper.ProblemMapper;
import com.example.problem.service.ContestVisibilityService;
import com.example.problem.service.ProblemMetadataService;
import com.example.problem.service.TestCaseIndexAllocator;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** Uses a dedicated MySQL 8 test database with database/schema.sql and read access to Performance Schema lock waits. */
@SpringJUnitConfig(ProblemMetadataMySqlTests.DatabaseConfig.class)
@EnabledIfEnvironmentVariable(named = "OJ_METADATA_MYSQL_URL", matches = "jdbc:mysql:.+")
class ProblemMetadataMySqlTests {
    @TestConfiguration
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = ProblemMapper.class)
    @Import({ProblemMetadataServiceImpl.class, ProblemServiceImpl.class, ProblemTagCatalogServiceImpl.class})
    static class DatabaseConfig {
        @Bean DataSource dataSource() {
            return new DriverManagerDataSource(System.getenv("OJ_METADATA_MYSQL_URL"),
                    System.getenv("OJ_METADATA_MYSQL_USER"), System.getenv("OJ_METADATA_MYSQL_PASSWORD"));
        }

        @Bean SqlSessionFactory sqlSessionFactory(DataSource source, SqlProbe probe) throws Exception {
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setMapperLocations(new org.springframework.core.io.support.PathMatchingResourcePatternResolver()
                    .getResources("classpath*:mapper/**/*.xml"));
            factory.setPlugins(probe);
            return factory.getObject();
        }

        @Bean DataSourceTransactionManager transactionManager(DataSource source) {
            return new DataSourceTransactionManager(source);
        }

        @Bean SqlProbe sqlProbe() { return new SqlProbe(); }
        @Bean ContestVisibilityService visibility() { return mock(ContestVisibilityService.class); }
        @Bean TestCaseIndexAllocator allocator() { return mock(TestCaseIndexAllocator.class); }
    }

    @Intercepts(@Signature(type = StatementHandler.class, method = "prepare", args = {Connection.class, Integer.class}))
    static class SqlProbe implements Interceptor {
        final ThreadLocal<Consumer<String>> observer = new ThreadLocal<>();

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            var callback = observer.get();
            if (callback != null) {
                var connection = (Connection) invocation.getArgs()[0];
                assertThat(connection.getAutoCommit()).isFalse();
                var statement = (StatementHandler) invocation.getTarget();
                callback.accept(statement.getBoundSql().getSql().replaceAll("\\s+", " ").trim()
                        .toLowerCase(Locale.ROOT));
            }
            return invocation.proceed();
        }
    }

    @Autowired ProblemMetadataService service;
    @Autowired SqlProbe probe;
    @Autowired DataSourceTransactionManager manager;
    JdbcTemplate jdbc;
    long id;
    final String key = "metadata-" + UUID.randomUUID();
    final String firstTag = "A_" + UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
    final String secondTag = "B_" + UUID.randomUUID().toString().toUpperCase(Locale.ROOT);

    @BeforeEach
    void seed() {
        jdbc = new JdbcTemplate(Objects.requireNonNull(manager.getDataSource()));
        assertThat(jdbc.queryForObject("SELECT @@session.transaction_isolation", String.class))
                .isEqualTo("REPEATABLE-READ");
        assertThat(jdbc.queryForList("""
                SELECT engine FROM information_schema.tables WHERE table_schema=DATABASE()
                AND table_name IN ('oj_problem','oj_problem_tag')
                """, String.class)).containsExactly("InnoDB", "InnoDB");
        jdbc.update("""
                INSERT INTO oj_problem(problem_key,title,description,input_description,output_description,
                    sample_input,sample_output,constraints_text,time_limit_ms,memory_limit_mb,supported_languages,
                    created_at,updated_at) VALUES (?,'old','','','','','','',1000,128,'JAVA',NOW(),'2020-01-01')
                """, key);
        id = jdbc.queryForObject("SELECT id FROM oj_problem WHERE problem_key=?", Long.class, key);
        for (String tag : List.of(firstTag, secondTag)) {
            jdbc.update("""
                    INSERT INTO oj_knowledge_tag(code,category,display_name,created_at,updated_at)
                    VALUES (?,'ALGORITHM',?,NOW(),NOW())
                    """, tag, tag);
        }
        jdbc.update("INSERT INTO oj_problem_tag(problem_id,tag_code,created_at) VALUES (?,?,NOW())", id, firstTag);
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM oj_problem_tag WHERE problem_id=?", id);
        jdbc.update("DELETE FROM oj_problem WHERE problem_key=?", key);
        jdbc.update("DELETE FROM oj_knowledge_tag WHERE code IN (?,?)", firstTag, secondTag);
    }

    private void metadata(String difficulty, String... tags) {
        var request = new ProblemMetadataDTO();
        request.setDifficulty(difficulty);
        request.setTagCodes(List.of(tags));
        service.updateMetadata(key, request);
    }

    private List<String> tags() {
        return jdbc.queryForList("SELECT tag_code FROM oj_problem_tag WHERE problem_id=? ORDER BY tag_code",
                String.class, id);
    }

    private static void await(CountDownLatch signal) {
        try {
            assertThat(signal.await(10, TimeUnit.SECONDS)).as("transaction synchronization").isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    /** Hold the first transaction open until the second reaches its locking read. */
    private void concurrent(Runnable first, Runnable second, boolean expectUpdate) throws Exception {
        var firstWritten = new CountDownLatch(1);
        var lockingRead = new CountDownLatch(1);
        var contenderId = new CompletableFuture<Long>();
        var statements = new ArrayList<String>();
        try (var worker = Executors.newSingleThreadExecutor()) {
            var contender = worker.submit(() -> {
                await(firstWritten);
                probe.observer.set(sql -> {
                    statements.add(sql);
                    if (sql.endsWith("for update")) {
                        contenderId.complete(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
                        lockingRead.countDown();
                    }
                });
                try {
                    second.run();
                } finally {
                    probe.observer.remove();
                }
            });
            new TransactionTemplate(manager).executeWithoutResult(status -> {
                first.run();
                firstWritten.countDown();
                await(lockingRead);
                long other = contenderId.join();
                assertThat(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class)).isNotEqualTo(other);
                org.awaitility.Awaitility.await().pollInSameThread().atMost(10, TimeUnit.SECONDS).until(() ->
                        jdbc.queryForObject("""
                                SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                                JOIN performance_schema.threads waiter ON waiter.thread_id=w.requesting_thread_id
                                JOIN performance_schema.threads holder ON holder.thread_id=w.blocking_thread_id
                                WHERE waiter.processlist_id=? AND holder.processlist_id=CONNECTION_ID()
                                """, Integer.class, other) > 0);
            });
            contender.get(15, TimeUnit.SECONDS);
        }
        assertThat(statements.getFirst()).startsWith("select ").contains("from oj_problem", "problem_key")
                .endsWith("for update");
        var updates = statements.stream().filter(sql -> sql.startsWith("update oj_problem ")).toList();
        if (expectUpdate) {
            assertThat(updates).singleElement().satisfies(sql -> assertThat(sql.replace(" ", ""))
                    .isEqualTo("updateoj_problemsetdifficulty=?,updated_at=?where(id=?)"));
        } else {
            assertThat(updates).isEmpty();
        }
    }

    @Test
    void concurrentTitleAndTagsBothSurvive() throws Exception {
        concurrent(() -> jdbc.update("UPDATE oj_problem SET title='new' WHERE id=?", id),
                () -> metadata("EASY", secondTag), true);
        assertThat(jdbc.queryForObject("SELECT title FROM oj_problem WHERE id=?", String.class, id)).isEqualTo("new");
        assertThat(tags()).containsExactly(secondTag);
    }

    @Test
    void archiveRejectsWaitingMetadataEdit() throws Exception {
        concurrent(() -> jdbc.update("UPDATE oj_problem SET archived=true WHERE id=?", id),
                () -> assertThatThrownBy(() -> metadata("HARD", secondTag)).isInstanceOfSatisfying(
                        BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(403)), false);
        assertThat(jdbc.queryForObject("SELECT archived FROM oj_problem WHERE id=?", Boolean.class, id)).isTrue();
        assertThat(tags()).containsExactly(firstTag);
    }

    @Test
    void lastMetadataWriterReplacesTheWholeSet() throws Exception {
        concurrent(() -> metadata("EASY", firstTag, secondTag), () -> metadata("HARD", secondTag), true);
        assertThat(jdbc.queryForObject("SELECT difficulty FROM oj_problem WHERE id=?", String.class, id))
                .isEqualTo("HARD");
        assertThat(tags()).containsExactly(secondTag);
    }

    @Test
    void secondInsertFailureRollsBackProblemAndTags() {
        var inserts = new ArrayList<String>();
        probe.observer.set(sql -> {
            if (sql.startsWith("insert into oj_problem_tag")) {
                inserts.add(sql);
                if (inserts.size() == 2) {
                    assertThat(tags()).containsExactly(secondTag);
                    long writer = jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class);
                    var reader = new TransactionTemplate(manager);
                    reader.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                    reader.executeWithoutResult(status -> {
                        assertThat(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class)).isNotEqualTo(writer);
                        assertThat(tags()).containsExactly(firstTag);
                    });
                    throw new IllegalStateException("injected second insert failure");
                }
            }
        });
        try {
            assertThatThrownBy(() -> metadata("HARD", secondTag, firstTag))
                    .hasRootCauseMessage("injected second insert failure");
        } finally {
            probe.observer.remove();
        }
        assertThat(inserts).hasSize(2);
        assertThat(tags()).containsExactly(firstTag);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM oj_problem WHERE id=? AND difficulty='UNSET' AND updated_at='2020-01-01'
                """, Integer.class, id)).isOne();
    }

    @Test
    void missingProblemKeepsNotFoundResponse() {
        assertThatThrownBy(() -> service.updateMetadata(key + "-missing", null))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(404));
    }
}
