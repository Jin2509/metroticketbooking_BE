# syntax=docker/dockerfile:1
# Stage build chạy trên kiến trúc của máy build (BUILDPLATFORM): file jar không phụ thuộc CPU,
# nên khi build image arm64 trên runner amd64 không phải chạy Maven qua giả lập QEMU (rất chậm).
FROM --platform=$BUILDPLATFORM maven:3.10.0-eclipse-temurin-27 AS build
WORKDIR /source
COPY pom.xml .
# Cache mount: thư mục ~/.m2 được giữ giữa các lần build, không nằm trong image
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q package -DskipTests \
&& java -Djarmode=tools -jar target/app.jar extract --layers --destination /extracted
FROM eclipse-temurin:25-jre
RUN apt-get update && apt-get install -y --no-install-recommends curl \
&& rm -rf /var/lib/apt/lists/* \
&& useradd --system --uid 10001 app
WORKDIR /app
# Thứ tự từ ít thay đổi -> hay thay đổi
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./
USER app
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75"
EXPOSE 8080
# readiness chỉ gồm trạng thái app + DB: mail/Redis chập chờn không làm container bị coi là hỏng.
# start-period dài vì app chạy Flyway và nối DB từ xa, có thể mất 2–3 phút mới mở cổng.
HEALTHCHECK --interval=10s --timeout=3s --start-period=180s --retries=6 \
CMD curl -fsS http://127.0.0.1:8080/actuator/health/readiness || exit 1
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
