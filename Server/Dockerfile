FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml ./
COPY src ./src
# Tests are a separate release gate; no .env, host target or runtime enters this build.
RUN mvn --batch-mode -DskipTests package

FROM eclipse-temurin:21-jre-jammy
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 fragpicker && useradd --uid 10001 --gid 10001 --no-create-home fragpicker
WORKDIR /app
RUN mkdir -p /app/.fragpicker-runtime/tmp /app/.fragpicker-runtime/media \
    && chown -R 10001:10001 /app
COPY --from=build --chown=10001:10001 /build/target/fragpicker-server-0.1.0-SNAPSHOT.jar /app/server.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/server.jar"]
