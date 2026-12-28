FROM maven:3.9-eclipse-temurin-21 AS build
# The bundled wrapper reads this variable as command line flags. The Maven image sets it to a folder.
ENV MAVEN_CONFIG=""
WORKDIR /build
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN ./mvnw -B -ntp -Dmaven.test.skip=true dependency:resolve dependency:resolve-plugins

COPY src/main ./src/main
RUN ./mvnw -B -ntp -Dmaven.test.skip=true -Djacoco.skip=true -Dspotless.check.skip=true package

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

RUN addgroup -S fluxgate && adduser -S fluxgate -G fluxgate
COPY --from=build /build/target/fluxgate-studio-mcp-*.jar /app/app.jar
USER fluxgate

EXPOSE 8091
# Outside a container the server listens on this machine only. Inside one it has to be reachable.
ENV SERVER_ADDRESS=0.0.0.0
# The other half of the memory is for threads, buffers and classes. A server without heap answers
# nothing any more, so it ends and the restart policy of the container starts a new one.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=50 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
