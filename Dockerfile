FROM eclipse-temurin:21-jdk AS build

WORKDIR /workspace

COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x ./mvnw

COPY src/ src/
RUN ./mvnw -B -ntp -DskipTests package \
    && cp target/*.jar /workspace/app.jar

FROM eclipse-temurin:21-jre AS runtime

WORKDIR /app

COPY --from=build --chown=0:0 --chmod=0444 /workspace/app.jar /app/app.jar
RUN mkdir -p /run/secrets \
    && chmod 0555 /app /run/secrets

USER 10001:10001
EXPOSE 8080

FROM runtime AS local
ENV SPRING_PROFILES_ACTIVE=local
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]

# The default build target requires an explicit staging profile at deployment.
FROM runtime AS cloud
USER 0:0
COPY --chown=0:0 --chmod=0555 scripts/start-cloud.sh /app/start-cloud.sh
RUN touch /app/.cloud-runtime \
    && chmod 0444 /app/.cloud-runtime
# Render runtime secret files are readable by group 1000; the UID stays unprivileged.
USER 10001:1000
ENTRYPOINT ["/app/start-cloud.sh"]
