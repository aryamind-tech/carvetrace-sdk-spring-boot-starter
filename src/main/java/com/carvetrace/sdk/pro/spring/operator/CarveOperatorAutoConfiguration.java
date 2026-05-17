/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.operator;

import com.carvetrace.sdk.operator.OperatorAutoResolver;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Conditional auto-configuration for {@link OperatorAutoResolver}.
 *
 * <p>The {@link SpringSecurityOperatorAutoResolver} bean is registered when :
 *
 * <ul>
 *   <li>{@link SecurityContextHolder} is on the classpath (spring-security present)
 *   <li>{@code carvetrace.operator.auto-resolve=true} (default)
 *   <li>No other {@link OperatorAutoResolver} bean is already defined (customer override wins)
 * </ul>
 *
 * <p>When spring-security is absent, no bean is registered ; callers depending on the resolver
 * receive {@link OperatorAutoResolver#none()} from the fallback bean below.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CarveOperatorProperties.class)
public class CarveOperatorAutoConfiguration {

    @Bean
    @ConditionalOnClass(SecurityContextHolder.class)
    @ConditionalOnProperty(
            prefix = "carvetrace.operator",
            name = "auto-resolve",
            havingValue = "true",
            matchIfMissing = true)
    @ConditionalOnMissingBean(OperatorAutoResolver.class)
    public OperatorAutoResolver springSecurityOperatorAutoResolver(CarveOperatorProperties props) {
        return new SpringSecurityOperatorAutoResolver(props);
    }

    /** Headless fallback : when no spring-security and no custom resolver, return empty. */
    @Bean
    @ConditionalOnMissingBean(OperatorAutoResolver.class)
    public OperatorAutoResolver noopOperatorAutoResolver() {
        return OperatorAutoResolver.none();
    }
}
