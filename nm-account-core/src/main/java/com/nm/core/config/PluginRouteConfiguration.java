package com.nm.core.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RequestPredicates;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * 将所有插件注册的路由汇总为一个 RouterFunction Bean。
 * 在容器初始化阶段先触发插件加载，再挂载路由。
 */
@Configuration
public class PluginRouteConfiguration {

    @Bean
    public RouterFunction<ServerResponse> pluginRoutes(PluginManager pluginManager) {
        pluginManager.loadAll();
        RouterFunctions.Builder builder = RouterFunctions.route();
        for (PluginManager.RouteDef def : pluginManager.getRoutes()) {
            builder = builder.route(
                    RequestPredicates.method(def.method()).and(RequestPredicates.path(def.pattern())),
                    def.handler());
        }
        return builder.build();
    }
}
