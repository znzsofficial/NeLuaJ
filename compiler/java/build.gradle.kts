import java.security.MessageDigest
import java.util.HexFormat

plugins { `java-library` }
java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
    targetCompatibility = JavaVersion.VERSION_17
}
tasks.withType<JavaCompile>().configureEach { options.release.set(17) }

// ECJ core 3.33.0. Never search the workstation JDK or download a compiler at runtime.
val ecj = providers.gradleProperty("neluaEcj").map { rootProject.file(it) }
    .orElse(provider {
        configurations.detachedConfiguration(dependencies.create("org.eclipse.jdt:ecj:3.33.0"))
            .apply { isTransitive = false }.singleFile
    }).map { jar ->
        require(jar.isFile && HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar.readBytes())) ==
                "f7686c4960cf70c2ebc5c500a73a8cfc04541b730c18f1c5c21329889b137f45") {
            "Expected Eclipse ECJ 3.33.0 (see tools/java-probe/README.md)"
        }
        jar
    }
dependencies {
    implementation(project(":language"))
    implementation(project(":host-contract"))
    implementation(files(ecj))
    testImplementation(libs.junit)
    testImplementation(libs.asm.tree)
}
// SDK access stays in desktop checks, outside IDE resources and production class paths.
tasks.test {
    providers.gradleProperty("neluaCheckAndroid").orNull?.let {
        val sdk = rootProject.file(it)
        inputs.file(sdk)
        systemProperty("neluaCheckAndroid", sdk.absolutePath)
    }
}
// Class signatures are data for the ECJ name environment, never D8 program inputs.
val platform = tasks.register<Exec>("buildJavaPlatform") {
    val out = layout.buildDirectory.file("platform/nelua-platform.zip")
    val generator = rootProject.file("tools/java-platform")
    inputs.dir(generator)
    outputs.file(out)
    workingDir(rootProject.projectDir)
    val launcher = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
    executable(launcher.get().executablePath.asFile)
    args("--source", "21", "tools/java-platform/BuildPlatform.java", out.get().asFile.absolutePath)
    doFirst { out.get().asFile.parentFile.mkdirs() }
}
tasks.processResources { from(platform) }

// Separate workers keep ECJ startup and the three in-memory indexes independent.
val platformProbes = listOf("Baseline", "Sdk", "Signatures", "Verify").map { mode ->
    tasks.register<JavaExec>("probePlatform$mode") {
        dependsOn(tasks.testClasses)
        classpath = sourceSets.test.get().runtimeClasspath
        mainClass.set("com.nekolaska.compiler.PlatformProbe")
        javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
        maxHeapSize = "128m"
        val sdk = providers.gradleProperty("neluaCheckAndroid").map { rootProject.file(it) }
        val libs = providers.gradleProperty("neluaDeckLibs").map { rootProject.file(it) }
        val sample = rootProject.file("samples/lua-cards/mixed")
        doFirst {
            require(sdk.isPresent) { "Set -PneluaCheckAndroid to a local android.jar" }
            args(mode, sdk.get(), sample)
            libs.orNull?.let { args(it) }
        }
    }
}
tasks.register("probeJavaPlatform") {
    group = "verification"
    description = "Compare the bundled platform with a local SDK without packaging SDK bytes."
    dependsOn(platformProbes)
}
