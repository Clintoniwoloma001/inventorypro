# syntax=docker/dockerfile:1.7
# InventryPro API. Build context: the repository root.

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY apps/api/pom.xml apps/api/lombok.config apps/api/
COPY database/migrations database/migrations
COPY apps/api/src/main apps/api/src/main
# The Maven cache survives between builds, so only the first build downloads dependencies.
# Tests are not compiled here; they run in CI with Testcontainers (mvn test).
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -f apps/api/pom.xml -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre
RUN groupadd --system inventrypro && useradd --system --gid inventrypro --home-dir /app --shell /usr/sbin/nologin inventrypro \
 && mkdir -p /app /var/lib/inventrypro/storage && chown -R inventrypro:inventrypro /var/lib/inventrypro
WORKDIR /app
COPY --from=build /src/apps/api/target/inventrypro-api.jar /app/inventrypro-api.jar
USER inventrypro
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/inventrypro-api.jar"]
