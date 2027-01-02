package com.superstar.web.config;

import com.fasterxml.jackson.core.StreamReadConstraints;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 限制 JSON 解析深度/字符串/数字长度，深嵌套或超大字段由控制器 advice 转为 400。 */
@Configuration
public class JacksonConfig {
    @Bean
    public Jackson2ObjectMapperBuilderCustomizer hardenedJacksonConstraints() {
        return builder -> builder.postConfigurer(mapper -> mapper.getFactory().setStreamReadConstraints(
                StreamReadConstraints.builder()
                        .maxNestingDepth(64)
                        .maxStringLength(200_000)
                        .maxNumberLength(100)
                        .build()));
    }
}
