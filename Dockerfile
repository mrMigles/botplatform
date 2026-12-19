# syntax=docker/dockerfile:1
FROM maven:3.9.6-eclipse-temurin-21 AS builder
WORKDIR /workspace
# the image already ships Maven: no wrapper download (Maven Central rate limits CI with 429)
ENV MAVEN_OPTS="-Daether.connector.http.retryHandler.count=5 -Daether.connector.http.retryHandler.serviceUnavailable=429,503"
COPY pom.xml ./
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -DskipTests dependency:go-offline
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre-alpine
# fonts are needed for the /stats charts (Java2D, headless); ffmpeg converts audio for scripts
# (media.toVoice: WAV/MP3/... to a Telegram voice message)
RUN apk add --no-cache ca-certificates fontconfig ttf-dejavu ffmpeg && update-ca-certificates
RUN addgroup -S bot && adduser -S bot -G bot
USER bot
COPY --from=builder /workspace/target/botplatform-0.0.1-SNAPSHOT.jar /app.jar
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError -Djava.awt.headless=true -Dpolyglot.engine.WarnInterpreterOnly=false"
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s CMD wget -qO- http://127.0.0.1:${PORT:-8080}/status || exit 1
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app.jar"]
