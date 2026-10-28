package com.example.contest;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import javax.sql.DataSource;
import java.sql.SQLException;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {"spring.sql.init.mode=never", "spring.profiles.active=compatibility-test"})
@Import(ContestApplicationTests.DatabaseBoundary.class)
class ContestApplicationTests {

    @Test
    void contextLoads() {
    }

    /** Context wiring must never initialize, recover tasks from, or require a developer's database. */
    @TestConfiguration(proxyBeanMethods = false)
    static class DatabaseBoundary {
        @Bean
        DataSource dataSource() throws SQLException {
            DataSource dataSource = mock(DataSource.class);
            when(dataSource.getConnection()).thenThrow(new SQLException("No live database in context-wiring tests"));
            return dataSource;
        }
    }
}
