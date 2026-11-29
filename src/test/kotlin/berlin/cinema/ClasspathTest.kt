package berlin.cinema

import java.io.File
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * No class may be in two jars of the production classpath.
 *
 * The Docker image puts every jar of `/app/lib` on the classpath with a wildcard, and the JVM takes them in the order the file
 * system lists them, which differs between a Mac, a local Docker and Railway. With a class in two
 * jars, a different copy can win in each place: the first Railway deploy crashed with a
 * `NoSuchFieldError` because Ktor's kaml and the kotaml fork both shipped `com.charleskorn.kaml`.
 */
class ClasspathTest {

    @Test
    fun `every class of the production classpath is in exactly one jar`() {
        val classpath = System.getProperty("cinema.runtimeClasspath").orEmpty()
        val jars = classpath.split(File.pathSeparator).filter { it.endsWith(".jar") }.map(::File)
        assertTrue(jars.size > 50, "expected the runtime classpath from Gradle, got: $classpath")

        val owners = mutableMapOf<String, MutableList<String>>()
        for (jar in jars) {
            ZipFile(jar).use { zip ->
                zip.entries().asSequence()
                    .map { it.name }
                    // Multi-release variants and module descriptors legitimately repeat across jars.
                    .filter { it.endsWith(".class") && !it.startsWith("META-INF/") && !it.endsWith("module-info.class") }
                    .forEach { owners.getOrPut(it) { mutableListOf() } += jar.name }
            }
        }

        val duplicates = owners.filterValues { it.size > 1 }
        val summary = duplicates.values.groupingBy { it.sorted() }.eachCount().entries.joinToString("\n") { (inJars, count) -> "$count classes in $inJars" }
        assertEquals(emptyMap(), duplicates.mapValues { it.value.toList() }.entries.take(5).associate { it.toPair() }, summary)
    }
}
