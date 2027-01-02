# 多阶段构建：编译宿主 → 精简运行镜像
#
# 注意：插件实现（oauth / register / captcha / pilot）在独立仓库
# NanmoWeb/nm-account-plugins 构建，本镜像只包含宿主与契约（nm-account-core + plugin-api）。
# 插件 jar 不打进镜像，运行期通过卷挂载到 /app/plugins（见 docker-compose.yml）；
# 未挂载任何插件时站点仍能启动，但 /api/register 返回 503，且没有 OAuth 端点。
FROM maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /build
# 先拷 pom 与各模块源码，利用层缓存
COPY pom.xml .
COPY nm-account-plugin-api ./nm-account-plugin-api
COPY nm-account-core ./nm-account-core
RUN mvn -q -DskipTests package

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /build/nm-account-core/target/nm-core-1.0.0-SNAPSHOT.jar app.jar
# 配置加密密钥目录（必须持久化，丢失将无法解密历史密文）
VOLUME ["/app/data"]
# 插件目录：由 docker-compose 挂载宿主 plugins/（内含 nm-plugin-*.jar）
RUN mkdir -p /app/plugins
VOLUME ["/app/plugins"]
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
