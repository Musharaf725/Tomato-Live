FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /workspace
COPY pom.xml ./
RUN attempt=1; \
    while [ "$attempt" -le 5 ]; do \
      mvn -B dependency:go-offline && break; \
      status=$?; \
      if [ "$attempt" -eq 5 ]; then \
        echo "Maven dependency resolution failed after $attempt attempts" >&2; \
        exit "$status"; \
      fi; \
      delay=$((attempt * 15)); \
      echo "Maven dependency resolution failed (attempt $attempt/5); retrying in ${delay}s" >&2; \
      sleep "$delay"; \
      attempt=$((attempt + 1)); \
    done
COPY src/ src/
RUN mvn -B -DskipTests package

FROM eclipse-temurin:17-jre
WORKDIR /app
RUN useradd --system --uid 10001 --create-home app
COPY --from=build --chown=app:app /workspace/target/*.jar /app/app.jar
ENV PORT=8080
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
EXPOSE 8080
USER app:app
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
