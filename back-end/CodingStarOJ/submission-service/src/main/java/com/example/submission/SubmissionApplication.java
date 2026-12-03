package com.example.submission;

import com.example.common.http.RequestCorrelationFilter;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Import;

@MapperScan("com.example.submission.mapper")
@ConfigurationPropertiesScan("com.example.common.properties")
@SpringBootApplication(scanBasePackages = {"com.example.submission", "com.example.clients.user", "com.example.clients.problem",
        "com.example.clients.contest", "com.example.clients.judge", "com.example.common"})
@Import(RequestCorrelationFilter.class)
public class SubmissionApplication {
    public static void main(String[] args) { SpringApplication.run(SubmissionApplication.class,args); }
}
