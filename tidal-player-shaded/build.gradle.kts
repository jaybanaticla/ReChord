import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.zip.ZipFile
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.Remapper

/*
 * The official TIDAL Player's playback engine, paired with the Media3 version it was
 * built and tested against.
 *
 * TIDAL's player-playback-engine 0.0.80 is compiled against androidx.media3 1.5.0 and
 * ReChord ships 1.11.0. Gradle can only put one Media3 on the classpath, and 1.11 is not
 * binary compatible with what the engine was compiled against: MediaDrmCallback now
 * returns MediaDrmCallback.Response (AbstractMethodError in TIDAL's DRM callback the
 * moment a protected track asks for a licence), the LoadControl.Parameters constructor
 * the engine calls no longer exists (NoSuchMethodError), and ExoPlayer grew abstract
 * methods TIDAL's ExtendedExoPlayer does not implement. That is the crash on play.
 *
 * So the engine gets its own private copy of Media3 1.5.0, moved to [RELOCATED] by
 * renaming package references in the bytecode — nothing else. TIDAL's playback logic,
 * DRM handling and event reporting are untouched; they simply resolve Media3 classes
 * under a different package name, out of reach of ReChord's 1.11. Built from Maven
 * Central artifacts at build time; no third-party binaries are committed.
 */

buildscript {
    repositories { mavenCentral() }
    dependencies { classpath("org.ow2.asm:asm-commons:9.8") }
}

val tidalPlayerVersion = "0.0.80"
val media3ForTidal = "1.5.0"
val relocated = "com/music/bitchord/tidal/media3v15"

val shade: Configuration by configurations.creating {
    isTransitive = false
    isCanBeConsumed = false
}

dependencies {
    shade("com.tidal.sdk:player-playback-engine:$tidalPlayerVersion@aar")
    listOf(
        "media3-common", "media3-exoplayer", "media3-datasource", "media3-decoder",
        "media3-extractor", "media3-container", "media3-database",
        "media3-exoplayer-dash", "media3-exoplayer-hls", "media3-datasource-okhttp",
    ).forEach { shade("androidx.media3:$it:$media3ForTidal@aar") }
}

abstract class ShadeTidalEngine : DefaultTask() {
    @get:InputFiles abstract val aars: ConfigurableFileCollection
    @get:Input abstract val relocatedPrefix: Property<String>
    @get:OutputFile abstract val output: RegularFileProperty

    @TaskAction
    fun shade() {
        val to = relocatedPrefix.get()
        val from = "androidx/media3"
        val fromDots = "androidx.media3"
        val toDots = to.replace('/', '.')
        val remapper = object : Remapper() {
            override fun map(internalName: String): String =
                if (internalName.startsWith("$from/")) to + internalName.removePrefix(from) else internalName

            // Class names held as strings: reflective lookups and Kotlin metadata.
            override fun mapValue(value: Any?): Any? = when (value) {
                is String -> when {
                    value.contains("$from/") -> value.replace("$from/", "$to/")
                    value.startsWith("$fromDots.") -> toDots + value.removePrefix(fromDots)
                    else -> value
                }
                else -> super.mapValue(value)
            }
        }
        val seen = HashSet<String>()
        val out = output.get().asFile
        out.parentFile.mkdirs()
        JarOutputStream(out.outputStream().buffered()).use { jar ->
            aars.files.sortedBy { it.name }.forEach { aar ->
                ZipFile(aar).use { zip ->
                    val classesJar = zip.getEntry("classes.jar") ?: return@use
                    val tmp = File.createTempFile("shade", ".jar")
                    zip.getInputStream(classesJar).use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    ZipFile(tmp).use { classes ->
                        classes.entries().asSequence().filter { !it.isDirectory }.forEach { e ->
                            if (!e.name.endsWith(".class")) return@forEach
                            val bytes = classes.getInputStream(e).use { it.readBytes() }
                            val reader = ClassReader(bytes)
                            val writer = ClassWriter(0)
                            reader.accept(ClassRemapper(writer, remapper), 0)
                            val name = remapper.map(e.name.removeSuffix(".class")) + ".class"
                            if (seen.add(name)) {
                                jar.putNextEntry(JarEntry(name))
                                jar.write(writer.toByteArray())
                                jar.closeEntry()
                            }
                        }
                    }
                    tmp.delete()
                }
            }
        }
    }
}

val shadeJar = tasks.register<ShadeTidalEngine>("shadeJar") {
    aars.from(shade)
    relocatedPrefix.set(relocated)
    output.set(layout.buildDirectory.file("libs/tidal-player-engine-shaded.jar"))
}
