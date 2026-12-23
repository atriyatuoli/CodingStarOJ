package com.example.coach;

import com.example.common.http.RequestCorrelationFilter;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.mybatis.spring.annotation.MapperScan;
import java.time.Clock;

@ConfigurationPropertiesScan(basePackages={"com.example.common.properties","com.example.coach"})
@SpringBootApplication(scanBasePackages={"com.example.coach","com.example.clients.user","com.example.common"})
@Import(RequestCorrelationFilter.class)
@EnableScheduling
@MapperScan("com.example.coach.mapper")
public class CoachApplication {
    @Bean Clock coachClock() { return Clock.systemUTC(); }
    public static void main(String[] args) { SpringApplication.run(CoachApplication.class,args); }
}
