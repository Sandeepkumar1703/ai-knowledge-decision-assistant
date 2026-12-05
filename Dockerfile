FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN for attempt in 1 2 3; do \
      mvn -B -U -Dmaven.wagon.http.retryHandler.count=5 clean package -DskipTests && exit 0; \
      if [ "$attempt" -eq 3 ]; then exit 1; fi; \
      echo "Maven build failed (attempt $attempt/3); retrying in 10 seconds." >&2; \
      sleep 10; \
    done; exit 1
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/target/*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
