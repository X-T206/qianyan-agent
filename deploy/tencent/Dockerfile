FROM node:24-bookworm-slim AS filesystem-mcp
WORKDIR /opt/filesystem-mcp
COPY filesystem-mcp/package.json filesystem-mcp/package-lock.json ./
RUN npm ci --ignore-scripts --omit=dev --no-audit --no-fund

FROM eclipse-temurin:17-jre-jammy
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl libstdc++6 \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 1001 appgroup \
    && useradd --uid 1001 --gid appgroup --no-create-home appuser \
    && mkdir -p /data/docs /data/group-files /app/config \
    && chown -R appuser:appgroup /data /app
WORKDIR /app
COPY --from=filesystem-mcp /usr/local/bin/node /usr/local/bin/node
COPY --from=filesystem-mcp /opt/filesystem-mcp /app/runtime/filesystem-mcp
COPY app.jar /app/app.jar
USER appuser
ENV TZ=Asia/Shanghai
EXPOSE 10010
HEALTHCHECK --interval=15s --timeout=5s --start-period=120s --retries=6 \
    CMD curl --fail --silent http://127.0.0.1:10010/api/actuator/health || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
