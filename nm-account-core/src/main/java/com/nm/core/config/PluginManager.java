package com.nm.core.config;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.sql.DataSource;

import com.nm.plugin.api.Plugin;
import com.nm.plugin.api.PluginContext;
import com.nm.plugin.api.RegistrationGuard;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * 统一的插件注册与加载机制（宿主侧）。
 *
 * <p>加载流程（启动期一次性完成）：
 * <ol>
 *   <li>扫描插件目录（默认 {@code plugins/}，可用环境变量 PLUGIN_DIR 或
 *       {@code plugin.dir} 属性覆盖）中的独立插件 jar：以宿主 classloader 为父
 *       构建 {@link URLClassLoader}，再用 {@link ServiceLoader} 读取其中
 *       {@code META-INF/services/com.nm.plugin.api.Plugin} 声明的插件；</li>
 *   <li>目录无插件时回退扫描 classpath（便于开发期直接依赖运行）；</li>
 *   <li>按声明顺序为每个插件构建隔离的 {@link DefaultPluginContext}；</li>
 *   <li>调用 {@link Plugin#init}，插件在此注册路由与扩展点；</li>
 *   <li>收集全部路由，交给 {@link PluginRouteConfiguration} 汇总为
 *       RouterFunction 挂载进 Spring MVC。</li>
 * </ol>
 * 卸载插件 = 从插件目录移除 jar，宿主零改动；核心与插件完全分开打包。</p>
 */
@Component
public class PluginManager {

    private static final Logger log = LoggerFactory.getLogger(PluginManager.class);

    /** 已注册的 HTTP 路由（pattern, method, handler）。 */
    public record RouteDef(String pattern, HttpMethod method,
                           HandlerFunction<ServerResponse> handler) {
    }

    private final List<Plugin> plugins = new ArrayList<>();
    private final List<RouteDef> routes = new ArrayList<>();
    private final Map<Class<?>, Object> extensions = new java.util.concurrent.ConcurrentHashMap<>();
    private final List<RegistrationGuard> guards = new CopyOnWriteArrayList<>();
    private final List<FailedPlugin> failures = new ArrayList<>();

    /** 初始化失败、已被跳过的插件：不出现在已加载列表，但会在 /api/plugins 标记为失败。 */
    public record FailedPlugin(String id, String name, String version, String error) {
    }

    private final DataSource dataSource;
    private final Environment environment;
    private final com.nm.plugin.api.SecretCipher secretCipher;

    public PluginManager(DataSource dataSource, Environment environment,
                         com.nm.plugin.api.SecretCipher secretCipher,
                         HostCapabilities hostCapabilities) {
        this.dataSource = dataSource;
        this.environment = environment;
        this.secretCipher = secretCipher;
        // 宿主能力先于插件装载登记，插件 init 时即可通过 getExtension 取用
        extensions.put(com.nm.plugin.api.SessionAuth.class, hostCapabilities);
        extensions.put(com.nm.plugin.api.AccountProvisioner.class, hostCapabilities);
    }

    /** 由 Spring 生命周期回调触发（见 PluginRouteConfiguration）。 */
    public synchronized void loadAll() {
        if (!plugins.isEmpty()) {
            return;
        }
        Set<String> loadedIds = new HashSet<>();
        int fromDir = loadFromPluginDirectory(loadedIds);
        if (fromDir == 0) {
            // 开发兜底：插件目录不存在/为空时，扫描 classpath（IDE 或依赖方式运行）
            loadFromClasspath(loadedIds);
        }
        log.info("[plugin] 共加载 {} 个插件, {} 条路由", plugins.size(), routes.size());
    }

    /** 从插件目录加载独立插件 jar，返回加载数量。 */
    private int loadFromPluginDirectory(Set<String> loadedIds) {
        String dir = environment.getProperty("plugin.dir",
                System.getenv("PLUGIN_DIR") != null ? System.getenv("PLUGIN_DIR") : "plugins");
        File pluginDir = new File(dir);
        File[] jars = pluginDir.listFiles((d, name) -> name.toLowerCase().endsWith(".jar"));
        if (jars == null || jars.length == 0) {
            return 0;
        }
        Arrays.sort(jars);
        List<URL> urls = new ArrayList<>();
        for (File jar : jars) {
            try {
                urls.add(jar.toURI().toURL());
            } catch (Exception e) {
                log.warn("[plugin] 跳过无法读取的 jar: {}", jar.getName());
            }
        }
        URLClassLoader classLoader = URLClassLoader.newInstance(
                urls.toArray(new URL[0]), Thread.currentThread().getContextClassLoader());
        int count = initAll(ServiceLoader.load(Plugin.class, classLoader), loadedIds, "dir:" + dir);
        return count;
    }

    /** 从当前 classpath 加载插件（开发模式兜底）。 */
    private void loadFromClasspath(Set<String> loadedIds) {
        initAll(ServiceLoader.load(Plugin.class), loadedIds, "classpath");
    }

    /** 逐个实例化并初始化插件；单个插件损坏只跳过它，不中断其余插件的装载。 */
    private int initAll(ServiceLoader<Plugin> loader, Set<String> loadedIds, String source) {
        int count = 0;
        Iterator<Plugin> it = loader.iterator();
        while (true) {
            Plugin plugin;
            try {
                if (!it.hasNext()) {
                    break;
                }
                plugin = it.next();
            } catch (ServiceConfigurationError e) {
                log.error("[plugin] 跳过无法实例化的插件（{}）: {}", source, e.getMessage());
                break; // ServiceLoader 迭代器内部状态已不可信，不再继续
            }
            if (loadedIds.add(plugin.id())) {
                initPlugin(plugin, source);
                count++;
            }
        }
        return count;
    }

    private void initPlugin(Plugin plugin, String source) {
        String id = "unknown";
        String name = "unknown";
        String version = "-";
        try {
            id = plugin.id();
            name = plugin.name();
            version = plugin.version();
        } catch (Throwable ignored) {
            // 连元信息都读不到也按 unknown 记录，不影响其他插件
        }
        log.info("[plugin] 加载插件: {} v{} ({}) [{}]", id, version, name, source);

        int routesBefore = routes.size();
        int guardsBefore = guards.size();
        Map<Class<?>, Object> extensionsBefore = new HashMap<>(extensions);
        try {
            plugin.init(new DefaultPluginContext(id));
            plugins.add(plugin);
        } catch (VirtualMachineError e) {
            throw e; // OOM 等不可恢复错误直接上抛，不做隔离
        } catch (Throwable t) {
            // 插件坏掉不能拖垮宿主：撤销它已注册的路由/守卫/扩展，其余插件照常装载
            if (routes.size() > routesBefore) {
                routes.subList(routesBefore, routes.size()).clear();
            }
            if (guards.size() > guardsBefore) {
                guards.subList(guardsBefore, guards.size()).clear();
            }
            extensions.clear();
            extensions.putAll(extensionsBefore);
            String error = briefError(t);
            failures.add(new FailedPlugin(id, name, version, error));
            log.error("[plugin] 插件 {} 初始化失败，已跳过（宿主继续启动）: {}", id, error, t);
        }
    }

    private static String briefError(Throwable t) {
        String msg = t.getMessage();
        return t.getClass().getSimpleName() + (msg == null || msg.isBlank() ? "" : ": " + msg);
    }

    public List<FailedPlugin> getFailures() {
        return List.copyOf(failures);
    }

    public List<Plugin> getPlugins() {
        return List.copyOf(plugins);
    }

    public List<RouteDef> getRoutes() {
        return List.copyOf(routes);
    }

    @SuppressWarnings("unchecked")
    public <T> Optional<T> getExtension(Class<T> type) {
        return Optional.ofNullable((T) extensions.get(type));
    }

    public List<RegistrationGuard> getGuards() {
        return List.copyOf(guards);
    }

    /* ---------- PluginContext 默认实现 ---------- */

    private class DefaultPluginContext implements PluginContext {

        private final String pluginId;
        private final Logger pluginLog;

        DefaultPluginContext(String pluginId) {
            this.pluginId = pluginId;
            this.pluginLog = LoggerFactory.getLogger("plugin." + pluginId);
        }

        @Override
        public DataSource getDataSource() {
            return dataSource;
        }

        @Override
        public PluginContext registerRoute(String pattern, String method,
                                           HandlerFunction<ServerResponse> handler) {
            routes.add(new RouteDef(pattern, HttpMethod.valueOf(method.toUpperCase()), handler));
            pluginLog.info("注册路由: {} {}", method, pattern);
            return this;
        }

        @Override
        public Map<String, String> getConfig() {
            // 绑定 application.yml 中 plugins.<id>.* 的扁平键值
            return org.springframework.boot.context.properties.bind.Binder
                    .get(environment)
                    .bind("plugins." + pluginId,
                          org.springframework.boot.context.properties.bind.Bindable
                                  .mapOf(String.class, String.class))
                    .orElseGet(Map::of);
        }

        @Override
        public <T> PluginContext registerExtension(Class<T> extensionType, T implementation) {
            extensions.put(extensionType, implementation);
            pluginLog.info("注册扩展点: {}", extensionType.getSimpleName());
            return this;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> Optional<T> getExtension(Class<T> extensionType) {
            return PluginManager.this.getExtension(extensionType);
        }

        @Override
        public PluginContext registerGuard(RegistrationGuard guard) {
            guards.add(guard);
            pluginLog.info("注册守卫: {}", guard.id());
            return this;
        }

        @Override
        public List<RegistrationGuard> getGuards() {
            return PluginManager.this.getGuards();
        }

        @Override
        public com.nm.plugin.api.SecretCipher getSecretCipher() {
            return secretCipher;
        }

        @Override
        public PluginContext log(String message) {
            pluginLog.info(message);
            return this;
        }
    }
}
