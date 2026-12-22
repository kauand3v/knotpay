# Engine image. Built by docker compose; see docs/docker.md.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /build
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
# Dependencies first, so that a source change does not download them again.
RUN ./mvnw -B -q dependency:go-offline
COPY src/ src/
# Tests and quality checks run with ./mvnw verify, not while building the image.
RUN ./mvnw -B -q -DskipTests package && cp target/settlement-engine-*.jar /build/engine.jar

FROM eclipse-temurin:21-jre
COPY --from=build /build/engine.jar /app/engine.jar
# Unprivileged: the engine needs no write access except /tmp.
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-jar", "/app/engine.jar"]
