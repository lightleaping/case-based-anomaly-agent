FROM gradle:8.12-jdk21 AS build
WORKDIR /workspace
COPY settings.gradle.kts build.gradle.kts ./
COPY apps/collector ./apps/collector
RUN --mount=type=cache,target=/home/gradle/.gradle,uid=1000,gid=1000,sharing=locked \
    gradle :apps:collector:installDist --no-daemon --console=plain --stacktrace
FROM eclipse-temurin:21-jre
COPY --from=build /workspace/apps/collector/build/install/collector /opt/collector
ENTRYPOINT ["/opt/collector/bin/collector"]

