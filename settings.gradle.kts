plugins {
    // Lets Gradle download a JDK 21 for the toolchain if none is installed locally.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "cinema-berlin"

dependencyResolutionManagement {
    // All repositories are declared here, so build scripts can't add their own.
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
    }
}
