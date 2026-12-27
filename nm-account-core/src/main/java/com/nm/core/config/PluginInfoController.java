package com.nm.core.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 插件运行时状态端点：展示当前已加载的插件，以及初始化失败的插件。 */
@RestController
public class PluginInfoController {

    private final PluginManager pluginManager;

    public PluginInfoController(PluginManager pluginManager) {
        this.pluginManager = pluginManager;
    }

    @GetMapping("/api/plugins")
    public List<Map<String, String>> plugins() {
        List<Map<String, String>> out = new ArrayList<>();
        for (com.nm.plugin.api.Plugin p : pluginManager.getPlugins()) {
            out.add(Map.of(
                    "id", p.id(),
                    "name", p.name(),
                    "version", p.version(),
                    "status", "running"));
        }
        // 失败详情只写日志，接口不暴露异常信息
        for (PluginManager.FailedPlugin f : pluginManager.getFailures()) {
            out.add(Map.of(
                    "id", f.id(),
                    "name", f.name(),
                    "version", f.version(),
                    "status", "failed"));
        }
        return out;
    }
}
