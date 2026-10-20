package com.example.server.config;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.jsontype.BasicPolymorphicTypeValidator;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import java.time.Duration;

/**
 * Redis 配置类
 * 符合阿里巴巴开发手册规范：
 * 1. 使用 JSON 序列化，避免 JDK 序列化的安全风险
 * 2. 配置连接池，提高性能
 * 3. 启用 Spring Cache 注解支持
 *
 * @author CodingStarOJ
 */
@Configuration
@EnableCaching
public class RedisConfig {

    /**
     * 反序列化白名单的包名前缀。
     *
     * 写入 JSON 的 {@code @class} 字段会被 Jackson 读回并实例化，因此这份名单是抵御
     * 反序列化攻击的唯一关口：凡是能往 Redis 里写数据的人，等于能选择本进程去加载哪个类。
     * 这里只放行缓存真正会用到的包，而不是 LaissezFaireSubTypeValidator（放行一切）。
     *
     * java.util 必须放行：开启类型信息后，集合实例会被写成
     * {@code ["java.util.ArrayList", [...]]}，拒绝它会让每个非空集合在读取时抛错。
     * 这是有意的取舍 —— java.util 下不存在能被滥用的 gadget，而任何未知的第三方类
     * （真正危险的来源）依旧会被拒绝。
     */
    private static final String[] ALLOWED_TYPE_PACKAGES = {
            "com.example.pojo.",
            "java.util.",
    };

    /**
     * 构造缓存序列化专用的 ObjectMapper。
     *
     * 两个 Bean 共用同一份配置，避免 RedisTemplate 与 CacheManager 的序列化格式出现分歧 ——
     * 一旦分歧，同一个 key 会写出两种格式，读回时就会反序列化失败。
     *
     * @return 已开启类型信息且带白名单校验的 ObjectMapper
     */
    private static ObjectMapper cacheObjectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        // 指定要序列化的域，field, get和set，以及修饰符范围，ANY是都有包括private和public
        mapper.setVisibility(PropertyAccessor.ALL, JsonAutoDetect.Visibility.ANY);

        BasicPolymorphicTypeValidator.Builder validatorBuilder = BasicPolymorphicTypeValidator.builder();
        for (String packagePrefix : ALLOWED_TYPE_PACKAGES) {
            validatorBuilder.allowIfSubType(packagePrefix);
        }
        // 开启默认类型信息，使缓存值能够还原为原始 POJO，而不是 LinkedHashMap
        mapper.activateDefaultTyping(validatorBuilder.build(), ObjectMapper.DefaultTyping.NON_FINAL);
        // 支持 Java 8 时间类型（LocalDateTime 等由 JavaTimeModule 序列化为字符串，无需类型信息）
        mapper.registerModule(new JavaTimeModule());

        return mapper;
    }

    /**
     * 构造使用 JSON 序列化的 Redis value 序列化器
     *
     * @return Jackson2JsonRedisSerializer
     */
    private static Jackson2JsonRedisSerializer<Object> cacheValueSerializer() {
        return new Jackson2JsonRedisSerializer<>(cacheObjectMapper(), Object.class);
    }

    /**
     * 配置 RedisTemplate
     * 使用 Jackson2JsonRedisSerializer 替代默认的 JDK 序列化
     */
    @Bean
    public RedisTemplate<String, Object> redisTemplate(RedisConnectionFactory connectionFactory) {
        RedisTemplate<String, Object> template = new RedisTemplate<>();
        template.setConnectionFactory(connectionFactory);

        // key 采用 String 的序列化方式，value 采用 JSON（带类型信息）
        StringRedisSerializer stringSerializer = new StringRedisSerializer();
        Jackson2JsonRedisSerializer<Object> serializer = cacheValueSerializer();

        // key 采用 String 的序列化方式
        template.setKeySerializer(stringSerializer);
        // hash 的 key 也采用 String 的序列化方式
        template.setHashKeySerializer(stringSerializer);
        // value 序列化方式采用 jackson
        template.setValueSerializer(serializer);
        // hash 的 value 序列化方式采用 jackson
        template.setHashValueSerializer(serializer);

        template.afterPropertiesSet();
        return template;
    }

    /**
     * 配置缓存管理器
     * 设置默认的缓存过期时间为 1 小时
     * 预定义缓存名称：problemDetail, problemList, problemAdmin
     */
    @Bean
    public CacheManager cacheManager(RedisConnectionFactory connectionFactory) {
        // 配置序列化
        RedisCacheConfiguration config = RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(Duration.ofHours(1))
                .serializeKeysWith(RedisSerializationContext.SerializationPair.fromSerializer(new StringRedisSerializer()))
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(cacheValueSerializer()))
                .disableCachingNullValues();

        // 预定义缓存名称
        return RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(config)
                .transactionAware()
                .initialCacheNames(java.util.Set.of("problemDetail", "problemList", "problemAdmin"))
                .build();
    }
}
