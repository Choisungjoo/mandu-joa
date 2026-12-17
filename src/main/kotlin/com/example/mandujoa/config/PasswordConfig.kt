package com.example.mandujoa.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.crypto.factory.PasswordEncoderFactories
import org.springframework.security.crypto.password.PasswordEncoder

/** BCrypt behind Spring's delegating encoder (ADR 0009 §2): stored hashes name their algorithm, so it can change later. */
@Configuration(proxyBeanMethods = false)
class PasswordConfig {
    @Bean
    fun passwordEncoder(): PasswordEncoder = PasswordEncoderFactories.createDelegatingPasswordEncoder()
}
