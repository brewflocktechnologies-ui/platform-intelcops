# syntax=docker/dockerfile:1
# ---- build: compile and package with the Maven wrapper (no host Maven needed) ----
FROM eclipse-temurin:25-jdk-noble AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN --mount=type=cache,target=/root/.m2 sed -i 's/\r$//' mvnw && chmod +x mvnw && ./mvnw -q -B dependency:go-offline
COPY src src
RUN --mount=type=cache,target=/root/.m2 ./mvnw -q -B -DskipTests package

# ---- runtime: JRE only, non-root, no secrets baked in ----
FROM eclipse-temurin:25-jre-noble
RUN useradd --system --uid 10001 --create-home agent
WORKDIR /app
COPY --from=build /src/target/txn-agent.jar app.jar
COPY playbooks playbooks
COPY config config
COPY sample-data/knowledge sample-data/knowledge
COPY evals/golden evals/golden
USER 10001
EXPOSE 8080
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError"
# exec form: the JVM is PID 1 and receives SIGTERM, so Spring's graceful shutdown and Temporal worker drain run.
ENTRYPOINT ["java", "-jar", "app.jar"]
