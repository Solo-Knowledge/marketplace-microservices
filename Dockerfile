# One Dockerfile for every app in the repo: MODULE picks which one
# (monolith | inventory-service | payment-service | order-service | gateway | web | wallet-provider).
ARG MODULE=monolith

FROM eclipse-temurin:25-jdk AS build
ARG MODULE
WORKDIR /workspace

# Dependencies first, so this layer is reused until a pom.xml changes.
COPY mvnw ./
COPY .mvn .mvn
COPY pom.xml ./
COPY common/pom.xml common/
COPY monolith/pom.xml monolith/
COPY payment-service/pom.xml payment-service/
COPY inventory-service/pom.xml inventory-service/
COPY order-service/pom.xml order-service/
COPY gateway/pom.xml gateway/
COPY web/pom.xml web/
COPY wallet-provider/pom.xml wallet-provider/
RUN ./mvnw -B -pl ${MODULE} -am dependency:go-offline

# Tests run in CI; Testcontainers cannot start containers inside `docker build`.
COPY common/src common/src
COPY ${MODULE}/src ${MODULE}/src
RUN ./mvnw -B -pl ${MODULE} -am package -DskipTests && cp ${MODULE}/target/${MODULE}-*.jar app.jar

FROM eclipse-temurin:25-jre
WORKDIR /app
RUN useradd --system --no-create-home app
COPY --from=build /workspace/app.jar app.jar
USER app
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
EXPOSE 8080 8081 8082 8083 8084 8085 8090
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
