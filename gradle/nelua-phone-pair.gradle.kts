import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.HexFormat

// Applied by both the compiler producer and the independent Builder checkout.
// This is a freshness check for trusted local inputs, not a signature.
@CacheableTask
abstract class GenerateNeLuaPhonePair : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    abstract val host: ConfigurableFileCollection

    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    // Only used to recover the same relative paths Gradle tracks for the file tree.
    @get:Internal abstract val checkout: DirectoryProperty
    @get:OutputFile abstract val marker: RegularFileProperty

    private fun sha256(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { it.copyTo(DigestOutputStream(OutputStream.nullOutputStream(), digest)) }
        return digest.digest()
    }

    @TaskAction
    fun generate() {
        val root = checkout.get().asFile
        val digest = MessageDigest.getInstance("SHA-256")
        val files = sources.files.associateBy { it.relativeTo(root).invariantSeparatorsPath }
        for ((path, file) in files.toSortedMap()) {
            digest.update(path.toByteArray(Charsets.UTF_8))
            digest.update(0.toByte())
            digest.update(sha256(file))
        }
        val hex = HexFormat.of()
        val hostHash = hex.formatHex(sha256(host.singleFile))
        val sourceHash = hex.formatHex(digest.digest())
        val output = marker.get().asFile
        output.parentFile.mkdirs()
        output.writeText("schema=1\nhostSha256=$hostHash\nsourceSha256=$sourceHash\n", Charsets.UTF_8)
    }
}

val pairRoot = (extra["neluaPairRoot"] as File).absoluteFile.normalize()
val pairHost = extra["neluaPairHost"] as FileCollection
val pairSources = fileTree(pairRoot) {
    include("gradle/nelua-phone-pair.gradle.kts")
    for (module in listOf("language/frontend", "compiler/application", "compiler/phone", "compiler/jvm")) {
        include("$module/build.gradle.kts", "$module/src/main/**/*.kt", "$module/src/main/**/*.java",
            "$module/src/main/resources/**")
    }
    include("language/frontend/src/lexer/kotlin/**/*.kt")
    include("compiler/jvm/src/dex/**/*.java", "gradle/libs.versions.toml")
}
val pairOutput = layout.buildDirectory.file("generated/nelua-pair/META-INF/nelua.phone")
tasks.register<GenerateNeLuaPhonePair>("generateNeLuaPhonePair") {
    host.from(pairHost)
    sources.from(pairSources)
    checkout.set(pairRoot)
    marker.set(pairOutput)
}
