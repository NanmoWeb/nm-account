# 多阶段构建：编译 → 精简运行镜像
FROM maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /build
# 先拷 pom 与各模块源码，利用层缓存
COPY pom.xml .
COPY nm-account-plugin-api ./nm-account-plugin-api
COPY nm-account-plugin-oauth ./nm-account-plugin-oauth
COPY nm-account-plugin-register ./nm-account-plugin-register
COPY nm-account-plugin-turnstile ./nm-account-plugin-turnstile
COPY nm-account-core ./nm-account-core
RUN mvn -q -DskipTests package

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /build/nm-account-core/target/nm-core-1.0.0-SNAPSHOT.jar app.jar
# 插件单独打包，运行期由 PluginManager 从 plugins/ 目录装载
COPY --from=build /build/nm-account-plugin-oauth/target/nm-plugin-oauth-1.0.0-SNAPSHOT.jar plugins/
COPY --from=build /build/nm-account-plugin-register/target/nm-plugin-register-1.0.0-SNAPSHOT.jar plugins/
COPY --from=build /build/nm-account-plugin-turnstile/target/nm-plugin-turnstile-1.0.0-SNAPSHOT.jar plugins/
# 配置加密密钥目录（需持久化，建议挂载卷）
VOLUME ["/app/data"]
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
