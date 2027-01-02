# syntax=docker/dockerfile:1
FROM eclipse-temurin:21-jre-alpine

LABEL org.opencontainers.image.title="QualityOS Agent" \
      org.opencontainers.image.description="Java-native QA Agent Engine & Vue 3 Control Plane" \
      org.opencontainers.image.source="https://github.com/wychmod/qualityos-agent"

WORKDIR /app
RUN addgroup -S qualityos && adduser -S qualityos -G qualityos && mkdir -p /data/.qualityos && chown -R qualityos:qualityos /app /data

ARG JAR_FILE=qualityos-boot/target/qualityos-boot-*.jar
COPY ${JAR_FILE} /app/qualityos-boot.jar

ENV QUALITYOS_ROOT=/data/.qualityos \
    SERVER_ADDRESS=0.0.0.0 \
    SERVER_PORT=8080

EXPOSE 8080
VOLUME ["/data/.qualityos"]
USER qualityos

ENTRYPOINT ["java", "-Dqualityos.root=/data/.qualityos", "-jar", "/app/qualityos-boot.jar"]
CMD ["serve"]
