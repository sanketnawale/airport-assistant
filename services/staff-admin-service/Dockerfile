# syntax=docker/dockerfile:1

# Context MUST be the repository root:
#   docker build -f services/staff-admin-service/Dockerfile -t cloudnova/staff-admin-service:0.1.0 .
FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY shared shared
COPY services services
RUN chmod +x mvnw \
    && ./mvnw -q -B -pl services/staff-admin-service -am -DskipTests package \
    && find services/staff-admin-service/target -maxdepth 1 -name '*.jar' ! -name '*.original' \
       -exec cp {} /workspace/app.jar \;

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --home-dir /app app
WORKDIR /app
COPY --from=build --chown=10001:10001 /workspace/app.jar /app/app.jar
USER 10001
EXPOSE 8082
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/app.jar"]
