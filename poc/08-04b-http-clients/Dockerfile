FROM eclipse-temurin:21-jre
WORKDIR /app
ARG APP_MODULE
ARG APP_ARTIFACT
COPY ${APP_MODULE}/target/${APP_ARTIFACT}-1.0.0-SNAPSHOT.jar /app/app.jar
ENTRYPOINT ["java","-jar","/app/app.jar"]
