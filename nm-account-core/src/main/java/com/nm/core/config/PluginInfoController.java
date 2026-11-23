package com.nm.core.config;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 插件运行时状态端点：展示当前已加载的插件。 */
@RestController
public class PluginInfoController {

    private final PluginManager pluginManager;

    public PluginInfoController(PluginManager pluginManager) {
        this.pluginManager = pluginManager;
    }

    @GetMapping("/api/plugins")
    public List<Map<String, String>> plugins() {
        return pluginManager.getPlugins().stream()
                .map(p -> Map.of(
                        "id", p.id(),
                        "name", p.name(),
                        "version", p.version()))
                .toList();
    }
}
