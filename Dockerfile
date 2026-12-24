FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /workspace
COPY docker/settings-google.xml /tmp/settings-google.xml
COPY docker/settings-repo1.xml /tmp/settings-repo1.xml
COPY pom.xml ./
RUN attempt=1; \
    while [ "$attempt" -le 6 ]; do \
      case "$(( (attempt - 1) % 3 ))" in \
        0) settings=/tmp/settings-google.xml ;; \
        1) settings=/tmp/settings-repo1.xml ;; \
        2) settings= ;; \
      esac; \
      echo "Maven dependency resolution attempt $attempt/6 using ${settings:-default settings}" >&2; \
      if [ -n "$settings" ]; then \
        if mvn -B -s "$settings" -Dmaven.wagon.http.retryHandler.count=5 dependency:go-offline; then status=0; else status=$?; fi; \
      else \
        if mvn -B -Dmaven.wagon.http.retryHandler.count=5 dependency:go-offline; then status=0; else status=$?; fi; \
      fi; \
      if [ "$status" -eq 0 ]; then break; fi; \
      if [ "$attempt" -eq 6 ]; then \
        echo "Maven dependency resolution failed after $attempt attempts" >&2; \
        exit "$status"; \
      fi; \
      echo "Maven dependency resolution failed; retrying in 10s" >&2; \
      sleep 10; \
      attempt=$((attempt + 1)); \
    done
COPY src/ src/
RUN attempt=1; \
    while [ "$attempt" -le 6 ]; do \
      case "$(( (attempt - 1) % 3 ))" in \
        0) settings=/tmp/settings-google.xml ;; \
        1) settings=/tmp/settings-repo1.xml ;; \
        2) settings= ;; \
      esac; \
      echo "Maven package attempt $attempt/6 using ${settings:-default settings}" >&2; \
      if [ -n "$settings" ]; then \
        if mvn -B -s "$settings" -Dmaven.wagon.http.retryHandler.count=5 -DskipTests package; then status=0; else status=$?; fi; \
      else \
        if mvn -B -Dmaven.wagon.http.retryHandler.count=5 -DskipTests package; then status=0; else status=$?; fi; \
      fi; \
      if [ "$status" -eq 0 ]; then break; fi; \
      if [ "$attempt" -eq 6 ]; then \
        echo "Maven package failed after $attempt attempts" >&2; \
        exit "$status"; \
      fi; \
      echo "Maven package failed; retrying in 10s" >&2; \
      sleep 10; \
      attempt=$((attempt + 1)); \
    done

FROM eclipse-temurin:17-jre
WORKDIR /app
RUN useradd --system --uid 10001 --create-home app
COPY --from=build --chown=app:app /workspace/target/*.jar /app/app.jar
ENV PORT=8080
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
EXPOSE 8080
USER app:app
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
