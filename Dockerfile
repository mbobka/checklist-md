# syntax=docker/dockerfile:1

# Whole build runs here; use build.ps1, which exports the "dist" stage to ./out.
FROM gradle:9.9.3-jdk25 AS build
WORKDIR /src

COPY settings.gradle.kts build.gradle.kts gradle.properties ./
COPY src src

ARG GRADLE_TASKS="check buildPlugin verifyPluginStructure"

# /home/gradle/.gradle is a VOLUME in the base image: without the cache mount nothing survives the step.
# The Gradle exit code goes to a file so that test reports are exported even when the build fails.
# PUBLISH_TOKEN (for publishPlugin) comes in as a BuildKit secret: it never lands in an image layer.
RUN --mount=type=cache,target=/home/gradle/.gradle \
    --mount=type=cache,target=/src/.intellijPlatform \
    --mount=type=secret,id=publish_token,env=PUBLISH_TOKEN,required=false \
    mkdir -p /out; \
    gradle --no-daemon --console=plain $GRADLE_TASKS; \
    echo $? > /out/exit-code; \
    if [ -d build/distributions ]; then cp -r build/distributions /out/; fi; \
    if [ -d build/reports ]; then cp -r build/reports /out/; fi

FROM scratch AS dist
COPY --from=build /out/ /
