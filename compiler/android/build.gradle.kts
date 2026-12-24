import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Properties

plugins { `java-library` }
java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
    targetCompatibility = JavaVersion.VERSION_17
}
tasks.withType<JavaCompile>().configureEach { options.release.set(17) }
val hybrid = gradle.extra["neluaFullIde"] as Boolean
tasks.test {
    inputs.dir(rootProject.file("tests/runtime/pipeline/Probe26"))
    inputs.dir(rootProject.file("tests/runtime/pipeline/ProbeDraw"))
    inputs.dir(rootProject.file("samples/lua-releases/phone"))
    inputs.dir(rootProject.file("samples/lua-cards/mixed"))
    providers.gradleProperty("neluaDeckLibs").orNull?.let {
        val libs = rootProject.file(it)
        inputs.files(libs.resolve("commons-csv-1.10.0.jar"), libs.resolve("circleimageview-3.1.0.aar"))
        systemProperty("neluaDeckLibs", libs.absolutePath)
    }
}
if (hybrid) {
    sourceSets.main { java.srcDir("src/hybrid/java") }
    sourceSets.test { java.srcDir("src/hybridTest/java") }
} else sourceSets.main { java.srcDirs("src/vmOnly/java", "src/noJava/java") }
dependencies {
    api(project(":host-contract"))
    implementation(project(":phone-compiler"))
    implementation(project(":language"))
    if (hybrid) implementation(project(":java-compiler"))
    if (hybrid) {
        val d8 = providers.gradleProperty("neluaPhoneD8").orNull
        require(d8 != null && rootProject.file(d8).isFile) { "Supply -PneluaPhoneD8=<upstream r8lib.jar>" }
        val jar = rootProject.file(d8)
        val digest = MessageDigest.getInstance("SHA-256")
        jar.inputStream().use { it.copyTo(DigestOutputStream(OutputStream.nullOutputStream(), digest)) }
        val pin = Properties().apply { rootProject.file("gradle/phone-r8.properties").inputStream().use { load(it) } }
        require(HexFormat.of().formatHex(digest.digest()) == pin.getProperty("jar")) {
            "Unexpected phone compiler. See docs/language-runtime/19-d8-toolchain.md"
        }
        implementation(files(jar))
        implementation(project(path = ":class-compiler", configuration = "androidClassCompiler"))
        implementation("org.ow2.asm:asm:${libs.versions.asm.get()}")
    }
    testImplementation(libs.junit)
    testRuntimeOnly(project(path = ":runtime-android", configuration = "androidHost"))
}
