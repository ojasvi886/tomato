# Build the Spring Boot application with the same Java major version used locally.
FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /workspace
COPY tomato-live/pom.xml ./pom.xml
COPY tomato-live/src ./src
RUN mvn -B -DskipTests package

FROM eclipse-temurin:25-jre
WORKDIR /app
ENV PORT=8080
EXPOSE 8080
COPY --from=build /workspace/target/*.jar /app/app.jar
ENTRYPOINT ["sh", "-c", "java -XX:MaxRAMPercentage=75 -Dserver.port=${PORT:-8080} -jar /app/app.jar"]
