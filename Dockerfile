FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY backend/ .
RUN mvn -B -ntp -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre-jammy
RUN apt-get update && apt-get install -y --no-install-recommends redis-server && rm -rf /var/lib/apt/lists/*
COPY --from=build /build/target/*.jar /app.jar
USER 10001
WORKDIR /tmp
CMD redis-server --bind 127.0.0.1 --save "" --appendonly no --maxmemory 16mb --maxmemory-policy allkeys-lru --daemonize yes && exec java -Xmx240m -XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1 -Xss512k -jar /app.jar --server.port=${PORT:-8080}
