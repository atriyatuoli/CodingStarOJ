package com.example.judge;

import com.example.common.properties.JudgeProperties;
import com.example.common.properties.JudgeServiceProperties;
import com.fasterxml.jackson.core.StreamReadConstraints;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@EnableConfigurationProperties({JudgeProperties.class, JudgeServiceProperties.class})
public class JudgeApplication {
    public static void main(String[] args) {
        SpringApplication.run(JudgeApplication.class, args);
    }

    @Bean
    Jackson2ObjectMapperBuilderCustomizer executionJsonLimits(JudgeServiceProperties properties) {
        return builder -> builder.postConfigurer(mapper -> mapper.getFactory().setStreamReadConstraints(
                StreamReadConstraints.builder().maxStringLength(properties.getMaxMessageBytes())
                        .maxNestingDepth(32).build()));
    }
}
