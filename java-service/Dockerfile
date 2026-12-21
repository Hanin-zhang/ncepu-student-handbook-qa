# Java 服务镜像（多阶段）
# 构建上下文 = 仓库根（需要 proto/ 与 config/）
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src

# 依赖层只跟随 pom。proto、模型配置和源码变更都不使它失效。
COPY java-service/pom.xml java-service/pom.xml
RUN cd java-service && mvn -B -ntp dependency:resolve -DincludeScope=runtime

COPY proto proto
# pom 的 maven-resources-plugin 从 ../config 复制 models.yaml 进 jar，
# 必须把 config/ 放进构建上下文，否则 jar 里没有该文件（运行期报 classpath 缺失）。
COPY config/models.yaml config/models.yaml
COPY java-service/src/main java-service/src/main
RUN cd java-service && mvn -B -ntp -Dmaven.test.skip=true package \
    && cp target/java-service-*.jar /src/app.jar \
    && java -Djarmode=tools -jar /src/app.jar extract --layers --destination /src/extracted

FROM eclipse-temurin:21-jre
WORKDIR /app
# 时区与非 root 运行
ENV TZ=Asia/Shanghai
RUN ln -snf /usr/share/zoneinfo/$TZ /etc/localtime && echo $TZ > /etc/timezone \
    && useradd -r -u 10001 -m appuser
# 依赖与业务代码分层，源代码修改后 TCR 可复用原有依赖层。
COPY --from=build /src/extracted/dependencies/ ./
COPY --from=build /src/extracted/spring-boot-loader/ ./
COPY --from=build /src/extracted/snapshot-dependencies/ ./
COPY --from=build /src/extracted/application/ ./
USER appuser
EXPOSE 8080
# 容器内 JVM 感知 cgroup 限制；生产按机器内存调 -Xmx
ENTRYPOINT ["java","-XX:MaxRAMPercentage=70","-Duser.timezone=Asia/Shanghai","-jar","/app/app.jar"]
