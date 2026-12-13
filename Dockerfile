FROM maven:3.9.6-eclipse-temurin-21 AS builder
WORKDIR /workspace

COPY pom.xml mvnw mvnw.cmd ./
COPY .mvn ./.mvn
RUN chmod +x mvnw && ./mvnw -B -ntp -DskipTests dependency:go-offline

COPY src ./src
RUN ./mvnw -B -ntp -DskipTests clean package

FROM eclipse-temurin:21-jre-alpine
# fonts are needed for the /stats charts (Java2D, headless)
RUN apk add --no-cache ca-certificates fontconfig ttf-dejavu && update-ca-certificates
RUN addgroup -S bot && adduser -S bot -G bot
USER bot
COPY --from=builder /workspace/target/botplatform-0.0.1-SNAPSHOT.jar /app.jar
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError -Djava.awt.headless=true -Dpolyglot.engine.WarnInterpreterOnly=false"
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s CMD wget -qO- http://127.0.0.1:${PORT:-8080}/status || exit 1
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app.jar"]
