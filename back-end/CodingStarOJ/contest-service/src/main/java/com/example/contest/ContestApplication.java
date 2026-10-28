package com.example.contest;

import com.example.common.http.RequestCorrelationFilter;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Import;

@MapperScan("com.example.contest.mapper")
@ConfigurationPropertiesScan(basePackages = "com.example.common.properties")
@SpringBootApplication(scanBasePackages = {"com.example.contest", "com.example.clients.user", "com.example.clients.submission",
        "com.example.clients.problem", "com.example.common"})
@Import(RequestCorrelationFilter.class)
public class ContestApplication {
    public static void main(String[] args) {
        SpringApplication.run(ContestApplication.class, args);
    }
}
