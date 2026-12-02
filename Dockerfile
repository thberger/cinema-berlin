# syntax=docker/dockerfile:1
#
# Two stages: Gradle builds the app on a JDK, and the image that runs on Railway has only a JRE and the jars.
# Railway uses this file automatically because it is in the repository root.

# ---- Build -------------------------------------------------------------------------------------
# JDK 21 is what the Gradle toolchain asks for, so Gradle downloads no JDK of its own.
FROM eclipse-temurin:21-jdk-noble AS build
WORKDIR /src

# The build files first: the dependency layer below stays cached until one of them changes,
# so a code change doesn't download every jar again.
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle/ gradle/
RUN ./gradlew --no-daemon --console=plain downloadDependencies

COPY src/main/ src/main/
# installDist puts the app jar and every dependency jar into build/install/cinema-berlin/lib.
# The app jar is split off, so the dependency jars become a layer of their own in the image.
RUN ./gradlew --no-daemon --console=plain installDist \
 && mkdir -p /out/deps /out/app \
 && mv build/install/cinema-berlin/lib/cinema-berlin-*.jar /out/app/ \
 && mv build/install/cinema-berlin/lib/* /out/deps/

# ---- Run ---------------------------------------------------------------------------------------
FROM eclipse-temurin:21-jre-noble
RUN useradd --system --uid 10001 --no-create-home app
WORKDIR /app
# Dependencies first (they rarely change, so this layer is reused), then the small app jar.
COPY --from=build /out/deps/ /app/lib/
COPY --from=build /out/app/ /app/lib/
COPY docker-entrypoint.sh /app/
# No USER line: the script starts the app as "app", and only needs root to hand it Railway's volume.

# Structured logs: Railway shows each JSON line with its fields. Override with LOG_FORMAT=plain.
ENV LOG_FORMAT=json
# Railway sets PORT; the app reads it and listens on 0.0.0.0. 8080 is only the local default.
EXPOSE 8080

# Exec form, so SIGTERM on a redeploy reaches the JVM and Ktor shuts down cleanly.
# The heap follows the container's memory limit; an OutOfMemoryError ends the process, so Railway restarts it.
# The java launcher expands the lib/* wildcard itself.
ENTRYPOINT ["/app/docker-entrypoint.sh", "java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-cp", "/app/lib/*", "berlin.cinema.ApplicationKt"]
