# nexxo-fp: 315b18ea
FROM node:26-alpine AS web
WORKDIR /src
COPY web/package.json web/package-lock.json web/
RUN cd web && npm ci
COPY web web
RUN cd web && npm run build

FROM eclipse-temurin:25-jdk AS api
WORKDIR /src
COPY api .
COPY --from=web /src/web/dist src/main/resources/static
# Maven Central sometimes answers 429 (Too Many Requests) to shared build machines, so try up to 3 times.
RUN for attempt in 1 2 3; do ./gradlew bootJar --no-daemon && exit 0; echo "build attempt $attempt failed"; sleep $((attempt * 20)); done; exit 1

FROM eclipse-temurin:25-jre
RUN useradd --system app
USER app
COPY --from=api /src/build/libs/wallet-0.0.1-SNAPSHOT.jar /app.jar
ENV PORT=8080
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app.jar"]
