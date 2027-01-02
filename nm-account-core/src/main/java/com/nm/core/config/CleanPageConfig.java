package com.nm.core.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 干净页面地址：站内链接不带 .html，旧地址仍可直接访问。
 */
@Configuration
public class CleanPageConfig implements WebMvcConfigurer {

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addViewController("/status").setViewName("forward:/status.html");
        registry.addViewController("/register").setViewName("forward:/register.html");
        registry.addViewController("/login").setViewName("forward:/login.html");
        registry.addViewController("/admin").setViewName("forward:/admin.html");
        registry.addViewController("/profile").setViewName("forward:/profile.html");
        registry.addViewController("/pilot").setViewName("forward:/pilot.html");
    }
}
