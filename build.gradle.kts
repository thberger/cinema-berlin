plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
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
    implementation(libs.ktor.server.auth)
    implementation(libs.ktor.server.auth.jwt)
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
    implementation(libs.kotaml)

    implementation(libs.logback.classic)
    implementation(libs.logstash.logback.encoder)

    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}
