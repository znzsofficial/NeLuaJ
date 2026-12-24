import java.util.jar.JarFile
import javax.inject.Inject
import org.gradle.api.file.FileSystemOperations

plugins { java }

java { toolchain.languageVersion.set(JavaLanguageVersion.of(21)) }

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
    options.encoding = "UTF-8"
    options.compilerArgs.add("-proc:none")
    options.debugOptions.debugLevel = "source,lines"
}

// Do not resolve :runtime-core as a dependency. Its JVM-only platform and SPI
// would both be wrong for Android, including on the rewriter's lookup path.
val originalCore = sourceSets.create("originalCore") {
    java.setSrcDirs(listOf("../../runtime/core/src/main/java", "../../runtime/core/src/android/java"))
    java.exclude("org/luajvm/tools/**")
}
val rewriter = sourceSets.create("rewriter") {
    java.srcDir("../../tests/runtime/art")
    java.include("org/luajvm/rewriter/*.java", "PrepareCore.java")
}
val contractScope = configurations.dependencyScope("contractScope")
val contractJar = configurations.resolvable("contractJar") {
    extendsFrom(contractScope.get())
    isTransitive = false
}
configurations.named(originalCore.compileOnlyConfigurationName) { extendsFrom(contractScope.get()) }
configurations.compileOnly { extendsFrom(contractScope.get()) }
dependencies {
    contractScope(project(":host-contract"))
    // Keep the HostBundle tool classpath independent of the compiler's ASM version.
    add(rewriter.implementationConfigurationName, "org.ow2.asm:asm:9.9@jar")
    add(rewriter.implementationConfigurationName, "org.ow2.asm:asm-commons:9.9@jar")
}

interface OutputCleanup {
    @get:Inject val files: FileSystemOperations
}

val originalClasses = tasks.named<JavaCompile>(originalCore.compileJavaTaskName).flatMap { it.destinationDirectory }
val rewrittenClasses = layout.buildDirectory.dir("generated/android-core")
val prepareAndroidCore = tasks.register<JavaExec>("prepareAndroidCore") {
    description = "Rewrite Android core API calls and recompute stack frames."
    mainClass.set("org.luajvm.rewriter.PrepareCore")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    classpath(rewriter.runtimeClasspath, originalClasses, contractJar)
    inputs.dir(originalClasses).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(rewrittenClasses)
    val input = originalClasses
    val destination = rewrittenClasses.get().asFile
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(input.get().asFile.absolutePath, destination.absolutePath)
    })
    // PrepareCore only writes current classes. Remove obsolete ones on each actual transform.
    val cleanup = objects.newInstance<OutputCleanup>().files
    doFirst { cleanup.delete { delete(destination) } }
}

// The platform provider and the two portable host layers are compiled *after*
// the core rewrite. The Android framework-facing sources stay in their consumers.
sourceSets.main {
    java.srcDirs("../../runtime/async/src/main/java", "../../runtime/host/src/main/java")
    resources.srcDir("../../runtime/core/src/main/resources")
    resources.include("META-INF/**")
}
dependencies { compileOnly(files(prepareAndroidCore)) }

// Standalone consumers need a self-contained JAR. Embedded consumers already
// depend on :host-contract, so do not package and subsequently strip its classes.
fun Jar.configureHost(standalone: Boolean) {
    archiveFileName.set(if (standalone) "nelua-host.jar" else "nelua-embedded-runtime.jar")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    duplicatesStrategy = DuplicatesStrategy.FAIL
    from(prepareAndroidCore) { include("**/*.class") }
    if (standalone) {
        // Only embedded-runner installs the interactive debugger. Exported applications
        // never need its hook, control objects or snapshot classes.
        exclude("com/nekolaska/host/VmDebugger*.class")
        from(zipTree(contractJar.flatMap { it.elements }.map { it.single().asFile })) {
            include("**/*.class")
            // Runtime consumes linked classes and merged resources only.
            exclude("com/nekolaska/config/ProjectLibraries*.class", "com/nekolaska/layout/AarValues*.class")
            exclude("com/nekolaska/config/AarManifest*.class", "com/nekolaska/config/LibraryIndex*.class")
        }
    }
    from("../../runtime/core/src/main/resources/META-INF/LICENSE-luajvm.txt") { rename { "LICENSE" } }

    val archive = archiveFile
    doLast {
        JarFile(archive.get().asFile).use { jar ->
            val spi = "META-INF/services/org.luajvm.spi.CoroutineThreads"
            for (path in listOf("LICENSE", "META-INF/LICENSE-lua.txt", "META-INF/LICENSE-luajvm.txt",
                    "META-INF/nelua.runtime", spi, "org/luajvm/core/LuaThread.class",
                    "org/luajvm/android/compat/JavaApiCompat.class",
                    "org/luajvm/android/runtime/AndroidCoroutineThreads.class",
                    "com/nekolaska/async/TaskScope.class", "com/nekolaska/modules/LuaRuntime.class")) {
                check(jar.getEntry(path) != null) { "Missing Android host entry $path" }
            }
            val provider = jar.getInputStream(jar.getEntry(spi)).bufferedReader().use { it.readText().trim() }
            for (path in listOf("com/nekolaska/rules/JavaArity.class", "com/nekolaska/layout/LayoutSpec.class")) {
                check((jar.getEntry(path) != null) == standalone) { "Wrong contract packaging for $path" }
            }
            check(provider == "org.luajvm.android.runtime.AndroidCoroutineThreads") { "Unexpected SPI: $provider" }
            val forbidden = listOf("org/luajvm/rewriter/", "org/objectweb/asm/", "org/luajvm/tools/",
                "com/nekolaska/runtime/JvmCoroutineThreads")
            for (entry in jar.entries()) {
                check(forbidden.none { entry.name.startsWith(it) }) { "Unexpected host entry: " + entry.name }
            }
        }
    }
}

tasks.jar { configureHost(standalone = true) }
val embeddedJar = tasks.register<Jar>("embeddedJar") {
    from(sourceSets.main.get().output)
    configureHost(standalone = false)
}

// AGP consumes an archive, not a Java 21 variant or the build-tool classpath.
val androidHost = configurations.consumable("androidHost")
artifacts.add(androidHost.name, tasks.jar)
val embeddedHost = configurations.consumable("embeddedHost")
artifacts.add(embeddedHost.name, embeddedJar)
