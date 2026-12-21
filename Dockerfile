# One Dockerfile for every app in the repo: MODULE picks which one
# (catalog-service | inventory-service | cart-service | payment-service | shipping-service | notification-service | order-service | order-query-service | gateway | web | wallet-provider).
ARG MODULE=catalog-service

FROM eclipse-temurin:25-jdk AS build
ARG MODULE
WORKDIR /workspace

# Maven's local repository is a BuildKit cache mount shared by every image and every build, so a
# dependency is downloaded once. "locked": the local repository is not safe for parallel writers, so
# parallel image builds take turns and only the first one downloads.
COPY mvnw ./
COPY .mvn .mvn
COPY pom.xml ./
COPY common/pom.xml common/
COPY catalog-service/pom.xml catalog-service/
COPY payment-service/pom.xml payment-service/
COPY shipping-service/pom.xml shipping-service/
COPY notification-service/pom.xml notification-service/
COPY inventory-service/pom.xml inventory-service/
COPY cart-service/pom.xml cart-service/
COPY order-service/pom.xml order-service/
COPY order-query-service/pom.xml order-query-service/
COPY gateway/pom.xml gateway/
COPY web/pom.xml web/
COPY wallet-provider/pom.xml wallet-provider/

# Tests run in CI; Testcontainers cannot start containers inside `docker build`.
COPY common/src common/src
COPY ${MODULE}/src ${MODULE}/src
RUN --mount=type=cache,id=maven-repo,target=/root/.m2,sharing=locked \
    ./mvnw -B -pl ${MODULE} -am package -DskipTests && cp ${MODULE}/target/${MODULE}-*.jar app.jar

FROM eclipse-temurin:25-jre
WORKDIR /app
# Compose may give a recreated container a new IP (two recreated together can swap theirs). By default
# the JVM keeps a resolved name for about 30 s and a failed lookup for 10 s, so a caller kept calling the
# old address after the callee came back. These are security properties, so -D cannot set them.
RUN printf 'networkaddress.cache.ttl=5\nnetworkaddress.cache.negative.ttl=1\n' \
        >> "$JAVA_HOME/conf/security/java.security" \
    && useradd --system --no-create-home app
COPY --from=build /workspace/app.jar app.jar
USER app
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
EXPOSE 8080 8081 8082 8083 8084 8085 8086 8087 8088 8089 8090
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
