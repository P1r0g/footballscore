FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /src
COPY . .
# Standalone builds use the Maven reactor and do not require host Java.
RUN --mount=type=cache,id=footballscore-maven,target=/root/.m2,sharing=locked \
    MAVEN_OPTS="-Xmx512m -XX:ActiveProcessorCount=4" mvn -B -ntp -DskipTests clean package

FROM eclipse-temurin:21.0.9_10-jre-noble AS runtime-base
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 football \
    && useradd --uid 10001 --gid 10001 --no-create-home football \
    && install -d -o football -g football /app/logs \
    && touch /app/logs/.keep
WORKDIR /app
USER 10001:10001
ENTRYPOINT ["java", "-XX:ActiveProcessorCount=2", "-XX:MaxRAMPercentage=60", "-jar", "/app/app.jar"]

FROM runtime-base AS runtime-ci
ARG MODULE
COPY ${MODULE}/target/${MODULE}-*.jar app.jar

FROM runtime-base AS runtime-local
ARG MODULE
COPY --from=build /src/${MODULE}/target/${MODULE}-*.jar app.jar
