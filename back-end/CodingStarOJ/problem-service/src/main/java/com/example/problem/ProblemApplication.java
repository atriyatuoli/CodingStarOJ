package com.example.problem;

import com.example.common.http.RequestCorrelationFilter;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Import;

@MapperScan("com.example.problem.mapper")
@ConfigurationPropertiesScan("com.example.common.properties")
@SpringBootApplication(scanBasePackages = {"com.example.problem", "com.example.clients.user", "com.example.clients.contest",
        "com.example.clients.submission", "com.example.clients.judge", "com.example.common"})
@Import(RequestCorrelationFilter.class)
public class ProblemApplication {
    public static void main(String[] args) { SpringApplication.run(ProblemApplication.class, args); }
}
