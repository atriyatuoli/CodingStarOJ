package com.example.contest.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 文档配置
 * 符合阿里巴巴开发手册规范
 *
 * @author CodingStarOJ
 */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI customOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("CodingStarOJ 在线判题系统 API")
                        .version("1.0.0")
                        .description("基于 Spring Boot 3 + Vue 3 的在线判题系统后端接口文档")
                        .contact(new Contact()
                                .name("CodingStarOJ Team")
                                .url("https://github.com/your-repo/CodingStarOJ"))
                        .license(new License()
                                .name("MIT License")
                                .url("https://opensource.org/licenses/MIT")));
    }
}
