package com.example.assignment;

import com.example.common.http.RequestCorrelationFilter;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.time.Clock;

@MapperScan("com.example.assignment.mapper")
@ConfigurationPropertiesScan({"com.example.common.properties", "com.example.assignment"})
@SpringBootApplication(scanBasePackages = {"com.example.assignment", "com.example.clients.user", "com.example.common"})
@Import(RequestCorrelationFilter.class)
public class AssignmentApplication {
    @Bean
    Clock assignmentClock() {
        return Clock.systemUTC();
    }

    public static void main(String[] args) {
        SpringApplication.run(AssignmentApplication.class, args);
    }
}
