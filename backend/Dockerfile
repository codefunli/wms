# Backend image: build the jar with Maven, run it on a JRE (design doc 8.31).
# Build from the backend folder: docker build -t wms-backend backend
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
# Dependencies first, so a code change does not download them again
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src src
RUN mvn -B -q -DskipTests package && cp target/wms-backend-*.jar /app.jar

FROM eclipse-temurin:21-jre
ENV TZ=Asia/Ho_Chi_Minh \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
RUN groupadd --system wms && useradd --system --gid wms --no-create-home wms
COPY --from=build /app.jar /opt/wms/app.jar
USER wms
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --retries=5 \
  CMD curl -fs http://localhost:8080/actuator/health || exit 1
ENTRYPOINT ["java", "-jar", "/opt/wms/app.jar"]
