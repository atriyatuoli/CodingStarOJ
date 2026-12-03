package com.example.user;

import com.example.common.http.RequestCorrelationFilter;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Import;

@MapperScan("com.example.user.mapper")
@ConfigurationPropertiesScan("com.example.common.properties")
@SpringBootApplication(scanBasePackages = {"com.example.user", "com.example.common"})
@Import(RequestCorrelationFilter.class)
public class UserApplication {
    public static void main(String[] args) {
        SpringApplication.run(UserApplication.class, args);
    }
}
