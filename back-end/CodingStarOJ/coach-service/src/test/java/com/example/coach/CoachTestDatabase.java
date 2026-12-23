package com.example.coach;

import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import org.h2.jdbcx.JdbcDataSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.util.UUID;

public final class CoachTestDatabase {
    private CoachTestDatabase() {}

    public static JdbcTemplate jdbc() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("coach-schema.sql")).execute(source);
        return new JdbcTemplate(source);
    }

    public static <T> T mapper(JdbcTemplate jdbc, Class<T> type) {
        try {
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(jdbc.getDataSource());
            factory.setMapperLocations(new PathMatchingResourcePatternResolver().getResources("classpath*:mapper/**/*.xml"));
            var sessions = factory.getObject();
            if (!sessions.getConfiguration().hasMapper(type)) sessions.getConfiguration().addMapper(type);
            return new SqlSessionTemplate(sessions).getMapper(type);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot load " + type.getName(), e);
        }
    }
}
