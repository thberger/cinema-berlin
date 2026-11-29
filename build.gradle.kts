plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kover)
    application
}

group = "berlin.cinema"
version = "0.1.0"

kotlin {
    // Compiles for and runs tests on JDK 21, whatever JDK runs Gradle itself.
    jvmToolchain(21)
}

application {
    // Top-level `fun main()` in Application.kt compiles to the class ApplicationKt.
    mainClass = "berlin.cinema.ApplicationKt"
}

dependencies {
    implementation(platform(libs.ktor.bom))

    // HTTP server (REST API, web UI, MCP endpoint)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.call.logging)
    implementation(libs.ktor.server.call.id)
    // gzip for JSON, HTML, CSS and JS: a whole day of showtimes is ~190 KB uncompressed
    implementation(libs.ktor.server.compression)
    implementation(libs.ktor.server.auth)
    implementation(libs.ktor.server.auth.jwt)
    // Signed session cookie for the optional web login (WEB_PASSWORD)
    implementation(libs.ktor.server.sessions)
    implementation(libs.ktor.serialization.kotlinx.json)

    // HTTP client for the source adapters
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.cio)
    implementation(libs.ktor.client.content.negotiation)
    // gzip/deflate: sends Accept-Encoding and decompresses (Yorck's page is 3 MB uncompressed)
    implementation(libs.ktor.client.encoding)

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.datetime)

    implementation(libs.mcp.kotlin.server)
    implementation(libs.jsoup)
    // Lets Kotlin see which jsoup methods may return null (e.g. selectFirst(): Element?). Compile time only.
    compileOnly(libs.jspecify)
    testCompileOnly(libs.jspecify)
    implementation(libs.kaml)

    implementation(libs.logback.classic)
    implementation(libs.logstash.logback.encoder)

    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.kotlinx.coroutines.test)
    // The official MCP client, so the tests talk to /mcp the way Claude does
    testImplementation(libs.mcp.kotlin.client)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    // ClasspathTest checks the production classpath (what the Docker image ships in lib/) for classes that
    // exist in two jars: with `-cp lib/*` their order is up to the file system. Lazy, for the configuration cache.
    val runtime = files(configurations.runtimeClasspath)
    jvmArgumentProviders += CommandLineArgumentProvider { listOf("-Dcinema.runtimeClasspath=${runtime.asPath}") }
}

// Downloads every jar the main build needs, without compiling anything. The Dockerfile runs it in a
// layer of its own before copying the sources, so a code change doesn't fetch the dependencies again.
// `files(...)` is lazy: the configurations are resolved only when the task runs, which keeps it
// compatible with the configuration cache.
tasks.register("downloadDependencies") {
    group = "build setup"
    description = "Downloads the main build's dependencies (used by the Dockerfile)."
    val needed = files(
        configurations.matching {
            it.isCanBeResolved && (it.name in setOf("compileClasspath", "runtimeClasspath") || it.name.startsWith("kotlinCompiler"))
        },
    )
    doLast { logger.lifecycle("${needed.files.size} dependency files ready") }
}

// The app with made-up showtimes (src/test/kotlin/berlin/cinema/dev/DemoServer.kt), for UI and MCP work
// without touching the cinema sites. It runs from the test classpath, so it never ships.
tasks.register<JavaExec>("runDemo") {
    group = "application"
    description = "Runs the app on http://localhost:8080 with demo data instead of the cinema sites."
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "berlin.cinema.dev.DemoServerKt"
}

// Fetches every source live once and prints a summary (src/test/kotlin/berlin/cinema/dev/SmokeCheck.kt).
// Manual only: `./gradlew smoke`, or `./gradlew smoke --args=--details` to include the film pages.
tasks.register<JavaExec>("smoke") {
    group = "verification"
    description = "Fetches all cinema sources live once and prints what came back. Never part of the test suite."
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "berlin.cinema.dev.SmokeCheckKt"
}
