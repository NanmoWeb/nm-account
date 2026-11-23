# 多阶段构建：编译 → 精简运行镜像
FROM maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /build
# 先拷 pom 与各模块源码，利用层缓存
COPY pom.xml .
COPY nm-plugin-api ./nm-plugin-api
COPY nm-plugin-oauth ./nm-plugin-oauth
COPY nm-plugin-register ./nm-plugin-register
COPY nm-core ./nm-core
RUN mvn -q -DskipTests package

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /build/nm-core/target/nm-core-1.0.0-SNAPSHOT.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
