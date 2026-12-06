FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml .
COPY provider/pom.xml provider/pom.xml
COPY consumer-http/pom.xml consumer-http/pom.xml
COPY consumer-feign/pom.xml consumer-feign/pom.xml
COPY provider/src provider/src
COPY consumer-http/src consumer-http/src
COPY consumer-feign/src consumer-feign/src
ARG APP_MODULE
ARG APP_ARTIFACT
RUN mvn -B -ntp -f pom.xml -pl "${APP_MODULE}" -am package -DskipTests
FROM eclipse-temurin:21-jre
WORKDIR /app
ARG APP_MODULE
ARG APP_ARTIFACT
COPY --from=build /workspace/${APP_MODULE}/target/${APP_ARTIFACT}-1.0.0-SNAPSHOT.jar app.jar
ENTRYPOINT ["java","-jar","/app/app.jar"]
