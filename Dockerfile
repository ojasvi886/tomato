# Build the Spring Boot application with the same Java major version used locally.
FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /workspace
COPY tomato-live/pom.xml ./pom.xml
COPY tomato-live/src ./src
RUN mvn -B -DskipTests package

FROM eclipse-temurin:25-jre
WORKDIR /app
ENV SERVER_PORT=8080
EXPOSE 8080
COPY --from=build /workspace/target/*.jar /app/app.jar
RUN useradd --system --uid 10001 --home-dir /app spring \
    && chown spring:spring /app/app.jar
USER 10001:10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
