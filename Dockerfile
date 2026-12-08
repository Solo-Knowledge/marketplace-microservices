FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace

# Dependencies first, so this layer is reused until a pom.xml changes.
COPY mvnw ./
COPY .mvn .mvn
COPY pom.xml ./
COPY monolith/pom.xml monolith/
RUN ./mvnw -B -pl monolith -am dependency:go-offline

# Tests run in CI; Testcontainers cannot start containers inside `docker build`.
COPY monolith/src monolith/src
RUN ./mvnw -B -pl monolith -am package -DskipTests

FROM eclipse-temurin:25-jre
WORKDIR /app
RUN useradd --system --no-create-home app
COPY --from=build /workspace/monolith/target/monolith-*.jar app.jar
USER app
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
