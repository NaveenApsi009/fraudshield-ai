FROM eclipse-temurin:17-jdk-alpine AS build
WORKDIR /app
COPY pom.xml mvnw ./
COPY .mvn .mvn
RUN chmod +x mvnw
COPY src src
RUN ./mvnw -B clean package -DskipTests

FROM eclipse-temurin:17-jre-alpine
WORKDIR /app
RUN addgroup -S fraudops && adduser -S fraudops -G fraudops && mkdir -p /app/data && chown -R fraudops:fraudops /app
COPY --from=build /app/target/fraud-copilot-*.jar app.jar
USER fraudops
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=25s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/actuator/health || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar", "--server.address=0.0.0.0", "--copilot.data-file=/app/data/workspace.json"]

