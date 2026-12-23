package com.example.mandujoa.api.ui

import org.springframework.context.annotation.Configuration
import org.springframework.http.CacheControl
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import java.time.Duration

/**
 * Lets browsers keep the built scripts and styles under `/assets/`. Their names carry a hash of the
 * content, so a new build has new names and an old copy is never used. The pages themselves keep
 * Spring Security's `no-store`. Private: the response may carry the user's CSRF cookie, so a shared
 * cache must not store it.
 */
@Configuration(proxyBeanMethods = false)
class BuiltFilesConfig : WebMvcConfigurer {
    override fun addResourceHandlers(registry: ResourceHandlerRegistry) {
        registry.addResourceHandler("/assets/**")
            .addResourceLocations("classpath:/static/assets/")
            .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePrivate().immutable())
    }
}
