package com.example.server;

import com.example.common.http.RequestCorrelationFilter;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Import;

@MapperScan("com.example.server.mapper")
@ConfigurationPropertiesScan(basePackages = "com.example.common.properties")
@SpringBootApplication(scanBasePackages = {"com.example.server", "com.example.clients.user", "com.example.clients.submission",
        "com.example.clients.judge", "com.example.clients.problem", "com.example.clients.contest", "com.example.common"})
@Import(RequestCorrelationFilter.class)
public class ServerApplication {
    public static void main(String[] args) {
        SpringApplication.run(ServerApplication.class, args);
    }
}
