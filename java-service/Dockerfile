# Java 服务镜像（多阶段）
# 构建上下文 = 仓库根（需要 proto/ 与 config/）
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src

# 先只拷 pom，利用层缓存
COPY java-service/pom.xml java-service/pom.xml
COPY proto proto
RUN cd java-service && mvn -B -ntp -q dependency:go-offline || true

COPY java-service java-service
RUN cd java-service && mvn -B -ntp -DskipTests package \
    && cp target/java-service-*.jar /src/app.jar

FROM eclipse-temurin:21-jre
WORKDIR /app
# 时区与非 root 运行
ENV TZ=Asia/Shanghai
RUN ln -snf /usr/share/zoneinfo/$TZ /etc/localtime && echo $TZ > /etc/timezone \
    && useradd -r -u 10001 -m appuser
COPY --from=build /src/app.jar /app/app.jar
USER appuser
EXPOSE 8080
# 容器内 JVM 感知 cgroup 限制；生产按机器内存调 -Xmx
ENTRYPOINT ["java","-XX:MaxRAMPercentage=70","-Duser.timezone=Asia/Shanghai","-jar","/app/app.jar"]
