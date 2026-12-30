FROM node:24-bookworm AS ui
WORKDIR /ui
COPY frontend/package*.json ./
RUN --mount=type=cache,target=/root/.npm npm ci
COPY frontend/ ./
RUN npm run build

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY src/ src/
COPY --from=ui /ui/dist/ src/main/resources/static/
# Shared build hosts can exhaust Maven Central's download quota.
RUN --mount=type=cache,target=/root/.m2 <<'BUILD'
set -eu
if mvn -B -ntp -Dmaven.test.skip=true package > /tmp/build.log 2>&1; then
  cat /tmp/build.log
else
  cat /tmp/build.log
  grep -Eq 'status code: 429|429 Too Many Requests' /tmp/build.log || exit 1
  echo '<settings><mirrors><mirror><id>google-central</id><mirrorOf>central</mirrorOf><url>https://maven-central.storage-download.googleapis.com/maven2/</url></mirror></mirrors></settings>' > /tmp/mirror.xml
  mvn -B -ntp -s /tmp/mirror.xml -Dmaven.test.skip=true package
fi
BUILD

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /build/target/*.jar ledgerx.jar
USER 10001
EXPOSE 8080
ENTRYPOINT ["java","-jar","ledgerx.jar"]
