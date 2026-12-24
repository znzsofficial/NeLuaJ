import com.android.build.api.dsl.Packaging
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.tasks.Jar
import org.gradle.jvm.toolchain.JavaToolchainService
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Properties
import java.util.UUID
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.kotlinAndroid)
}

val versionPropsFile = layout.projectDirectory.file("version.properties")
val versionProps = Properties().apply {
    versionPropsFile.asFile.inputStream().use { load(it) }
}
val verCode = versionProps.getProperty("VERSION_CODE").toInt()
val embeddedRunner = providers.gradleProperty("neluaEmbedded").orNull == "true"
val isolationProbe = providers.gradleProperty("ideIsolationProbe").orNull == "true"
// Standalone uses the same editor sources and application ID as the workbench
// comparison build, without registering the synthetic dependency chain.
val standaloneWorkbench = providers.gradleProperty("ideStandaloneWorkbench").orNull == "true"
val soraProbe = standaloneWorkbench || providers.gradleProperty("ideSoraProbe").orNull == "true"
val soraWorkbench = standaloneWorkbench || providers.gradleProperty("ideSoraWorkbench").orNull == "true"
val editorVariant = isolationProbe || standaloneWorkbench
val ideBuildTypes = listOf("debug", "release") + (if (editorVariant) listOf("ideProbe") else emptyList())
require(!standaloneWorkbench || !isolationProbe) { "Standalone workbench cannot include isolation probes" }
require(!soraProbe || editorVariant) { "ideSoraProbe requires -PideIsolationProbe=true" }
require(!soraWorkbench || soraProbe) { "ideSoraWorkbench requires -PideSoraProbe=true and -PideIsolationProbe=true" }

// Each opt-in mode copies only the extra top-level files it needs.
abstract class ProbeEditorAssets : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val scripts: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @get:Input abstract val rawNotices: Property<Boolean>

    init { rawNotices.convention(false) }

    @TaskAction fun collectScripts() {
        val dir = outputDir.get().asFile
        scripts.forEach {
            val name = if (rawNotices.get()) "raw/" + it.name.lowercase().replace('-', '_') else it.name
            it.copyTo(dir.resolve(name), overwrite = true)
        }
    }
}

// Deliberate maintenance operation, never a dependency of assemble/publish.
// Run separately, then build in a NEW invocation so Android reads the new code.
tasks.register("bumpVersionCode") {
    group = "versioning"
    description = "Increment VERSION_CODE explicitly; run alone, then build in a new invocation."
    val requestedTasks = gradle.startParameter.taskNames.toList()
    doLast {
        check(requestedTasks.size == 1) {
            "Run :app:bumpVersionCode alone, then assemble in a separate Gradle invocation."
        }
        val current = Properties().apply {
            versionPropsFile.asFile.inputStream().use { load(it) }
        }
        val next = Math.addExact(current.getProperty("VERSION_CODE").toInt(), 1)
        check(next > 0 && next <= 2_100_000_000) { "VERSION_CODE exceeds the Android limit." }
        current.setProperty("VERSION_CODE", next.toString())
        versionPropsFile.asFile.outputStream().use { current.store(it, null) }
        logger.lifecycle("VERSION_CODE=$next; rebuild in a new Gradle invocation.")
    }
}

android {
    namespace = "github.znzsofficial.neluaj"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    buildFeatures { buildConfig = true }
    defaultConfig {
        buildConfigField("boolean", "NELUA_EMBEDDED", "false")
        applicationId = "github.znzsofficial.neluaj"
        minSdk = 26
        //noinspection OldTargetApi
        targetSdk = 33
        val formatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmm")
        val formattedDateTime = LocalDateTime.now().format(formatter)
        versionCode = verCode
        versionName = "${verCode}_$formattedDateTime"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        if (editorVariant) {
            create("ideProbe") {
                initWith(getByName("debug"))
                applicationIdSuffix = if (soraWorkbench) ".ideprobe.workbench" else ".ideprobe"
                matchingFallbacks += "debug"
            }
        }
        create("standard") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".standard"
            matchingFallbacks += "debug"
        }
        release {
            isShrinkResources = false
            isMinifyEnabled = false
            multiDexEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    if (embeddedRunner) {
        buildTypes.getByName("debug").buildConfigField("boolean", "NELUA_EMBEDDED", "true")
    }
    // Keep IDE scripts at their established paths for the desktop runner and docs.
    // Standard starts from its own two assets; Builder replaces them with the project.
    sourceSets {
        getByName("main").assets.directories.clear()
        // Standard's legacy layout reader needs the lexer, but no AST or IDE frontend.
        getByName("standard").java.directories.add("../../language/frontend/src/lexer/kotlin")
        // Preserve Standard's narrow layout reader and existing document exclusions.
        getByName("standard").java.directories.add("../../ide/editor/src/main/java/com/nekolaska/layout")
        getByName("standard").java.directories.add("../../core/workspace/src/main/java")
        // Exclude ProbeEntry.java before adding shared IDE sources.
        if (standaloneWorkbench) getByName("ideProbe").java.directories.clear()
        for (ide in ideBuildTypes) {
            getByName(ide).apply {
                java.directories.addAll(listOf("src/legacyEditor/java", "../../ide/editor/src/main/java", "../../ide/editor/src/android/java",
                    "../../ide/workspace/src/main/java"))
                if (ide != "ideProbe" || soraProbe) java.directories.add("../../ide/sora/src/main/java")
                res.directories.add("../../ide/content/src/main/res")
                if (ide != "ideProbe" || soraWorkbench) assets.directories.add("../../ide/content/src/main/assets")
                // Embedded Debug gets both from :embedded-runner.
                if (ide != "debug" || !embeddedRunner) {
                    java.directories.add("../../runtime/host/src/android/java/com/nekolaska/layout")
                    java.directories.add("../../runtime/host/src/android/java/com/nekolaska/config")
                }
            }
        }
        getByName("test").java.directories.add("src/soraProbe/test")
        if (editorVariant) {
            // The private sample and workbench have different entry scripts and data directories.
            getByName("ideProbe").apply {
                manifest.srcFile("src/ide/AndroidManifest.xml")
                if (soraWorkbench) {
                    res.directories.clear()
                    res.directories.add("../../ide/content/src/main/res")
                    res.directories.add("src/soraWorkbench/res")
                }
                res.directories.add("src/ide/res")
                if (soraProbe) {
                    java.directories.add("src/soraProbe/java")
                    if (soraWorkbench) {
                        assets.directories.clear()
                        assets.directories.add("../../ide/content/src/main/assets")
                        assets.directories.add("src/main/assets")
                        assets.directories.add("src/soraWorkbench/assets")
                    } else {
                        assets.directories.add("src/soraProbe/assets")
                        assets.directories.add("../../ide/sora/src/main/assets")
                    }
                }
            }
        }
        for (ide in listOf("debug", "release")) {
            getByName(ide).apply {
                manifest.srcFile("src/ide/AndroidManifest.xml")
                assets.directories.add("src/main/assets")
                assets.directories.add("src/soraWorkbench/assets")
                java.directories.add("src/soraProbe/java")
                res.directories.add("src/ide/res")
            }
        }
    }
    androidResources {
        localeFilters.addAll(listOf(
            "en", "en-rAU", "en-rCA", "en-rGB", "en-rIN", "en-rXC",
            "ja",
            "zh", "zh-rCN", "zh-rHK", "zh-rTW",
        ))
    }
    packaging {
        resources {
            excludes.add("META-INF/androidx/emoji2/emoji2/LICENSE.txt")
        }
    }
    kotlin {
        jvmToolchain(17)
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
            freeCompilerArgs.addAll(
                "-Xno-call-assertions",
                "-Xno-receiver-assertions",
                "-Xno-param-assertions"
            )
        }
        compileOptions {
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
        }
    }
    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }
    configurations.all {
        exclude(group = "androidx.asynclayoutinflater", module = "asynclayoutinflater")
        exclude(group = "androidx.localbroadcastmanager", module = "localbroadcastmanager")
        exclude(group = "androidx.slidingpanelayout", module = "slidingpanelayout")
    }
    androidComponents {
        beforeVariants(selector().withBuildType("standard")) { variant ->
            // The shared test suite exercises IDE-only classes. Check Standard at the APK boundary.
            variant.hostTests.values.forEach { it.enable = false }
        }
        onVariants(selector().all()) { variant ->
            if (variant.buildType in listOf("debug", "release")) {
                // Builder replaces project assets. Keep the library notices with the IDE resources.
                val notices = tasks.register<ProbeEditorAssets>("collectSoraNotices" + variant.name.replaceFirstChar { it.uppercase() }) {
                    rawNotices.set(true)
                    scripts.from("../../ide/sora/src/main/assets/Sora-LICENSE.txt", "../../ide/sora/src/main/assets/Sora-NOTICE.txt")
                }
                variant.sources.res?.addGeneratedSourceDirectory(notices, ProbeEditorAssets::outputDir)
            }
            if (soraProbe && variant.buildType == "ideProbe") {
                val assetsTask = if (soraWorkbench) {
                    tasks.register<ProbeEditorAssets>("collectSoraWorkbenchNotices") {
                        scripts.from("../../ide/sora/src/main/assets/Sora-LICENSE.txt",
                            "../../ide/sora/src/main/assets/Sora-NOTICE.txt")
                    }
                } else {
                    tasks.register<ProbeEditorAssets>("collectProbeEditorAssets") {
                        scripts.from("src/main/assets/mods/editor/EditorSession.lua",
                            "src/main/assets/mods/editor/EditorAdapter.lua")
                    }
                }
                variant.sources.assets?.addGeneratedSourceDirectory(assetsTask, ProbeEditorAssets::outputDir)
            }
            variant.outputs.forEach { output ->
                val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH_mm_ss")
                val formattedDateTime = LocalDateTime.now().format(formatter)
                val label = when (variant.buildType) {
                    "standard" -> "NeLuaJ-Standard"
                    "ideProbe" -> when {
                        standaloneWorkbench -> "NeLuaJ-Workbench"
                        soraWorkbench -> "NeLuaJ-Sora-Workbench"
                        soraProbe -> "NeLuaJ-Sora-Probe"
                        else -> "NeLuaJ-IDE-Probe"
                    }
                    else -> project.name
                }
                val apkName = "$label-${defaultConfig.versionCode}-$formattedDateTime.APK"
                output.outputFileName.set(apkName)
            }
        }
    }
}

// Exclude whole IDE packages before compilation, never prune reflective Lua APIs from DEX.
val ideSources = listOf("agent", "ai", "editor", "home", "mcp").map { "com/nekolaska/$it/**" }
    .plus(listOf("Editor*.kt", "DraftJournal.kt", "FileTreeHistory.kt").map { "com/nekolaska/io/$it" })
tasks.withType<KotlinCompile>().configureEach {
    if (name == "compileStandardKotlin") exclude(ideSources)
}
tasks.withType<JavaCompile>().configureEach {
    if (name == "compileStandardJavaWithJavac") exclude(ideSources)
}

// One registry drives both filtering and verification, including nested classes.
// Some bridge classes are already absent from the nocglib archive; they still
// belong here so replacing that archive cannot silently reintroduce them.
val runtimeTakeoverClasses = setOf(
    "org/luaj/LuaString",
    "org/luaj/LuaUtf8String",
    "org/luaj/lib/jse/LuajavaLib",
    "org/luaj/lib/jse/CoerceJavaToLua",
    "org/luaj/lib/jse/CoerceLuaToJava",
    "org/luaj/lib/jse/JavaClass",
    "org/luaj/lib/jse/JavaConstructor",
    "org/luaj/lib/jse/JavaInstance",
    "org/luaj/lib/jse/JavaMethod",
    "org/luaj/lib/jse/JavaPackage",
    "org/luaj/lib/jse/JsePlatform",
    "org/luaj/lib/jse/JseIoLib"
)
val runtimeTakeoverExcludes = runtimeTakeoverClasses.flatMap {
    listOf("$it.class", "$it\$*.class")
}
val runtimeBaseJar = layout.projectDirectory.file("libs/luajpp_nocglib.jar")
val runtimePatchClasspath by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val runtimePatchToolchains = extensions.getByType<JavaToolchainService>()
val runtimePatchLauncher = runtimePatchToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(17)) }
val compileRuntimePatch = tasks.register<JavaCompile>("compileRuntimePatch") {
    source(rootProject.fileTree("gradle/runtime-patch/src/main/java") { include("**/*.java") })
    classpath = runtimePatchClasspath
    destinationDirectory.set(layout.buildDirectory.dir("runtime-patch/classes"))
    javaCompiler.set(runtimePatchToolchains.compilerFor { languageVersion.set(JavaLanguageVersion.of(17)) })
    options.release.set(17)
    options.encoding = "UTF-8"
}
val patchedRuntimeJar = layout.buildDirectory.file("runtime-patch/luajpp_nocglib_patched.jar")
val patchLuajppRuntime = tasks.register<JavaExec>("patchLuajppRuntime") {
    group = "build"
    description = "Apply maintenance patches to the pinned Android LuaJ++ runtime JAR."
    mainClass.set("neluaj.build.runtime.RuntimeJarPatch")
    classpath = files(compileRuntimePatch.flatMap { it.destinationDirectory }, runtimePatchClasspath)
    javaLauncher.set(runtimePatchLauncher)
    inputs.file(runtimeBaseJar).withPathSensitivity(PathSensitivity.NONE)
    outputs.file(patchedRuntimeJar)
    argumentProviders.add(CommandLineArgumentProvider {
        listOf("--app", runtimeBaseJar.asFile.absolutePath, patchedRuntimeJar.get().asFile.absolutePath)
    })
}
val compilerRuntimeJar = providers.gradleProperty("luajppCompilerJar").map(rootProject::file)
    .orElse(rootProject.layout.projectDirectory.file("tests/libs/luajpp.jar").asFile)
val compilerOverlay = providers.gradleProperty("luajppCompilerOverlay").map(String::toBoolean).orElse(false)
val patchedCompilerJar = layout.buildDirectory.file(compilerOverlay.map { overlay ->
    if (overlay) "runtime-patch/luajpp-try-transfer.jar" else "runtime-patch/luajpp-compiler-patched.jar"
})
tasks.register<JavaExec>("patchLuajppCompilerJar") {
    group = "build"
    description = "Generate a patched desktop or Builder compiler JAR from a supported baseline."
    mainClass.set("neluaj.build.runtime.RuntimeJarPatch")
    classpath = files(compileRuntimePatch.flatMap { it.destinationDirectory }, runtimePatchClasspath)
    javaLauncher.set(runtimePatchLauncher)
    inputs.file(compilerRuntimeJar).withPathSensitivity(PathSensitivity.NONE)
    inputs.property("overlay", compilerOverlay)
    outputs.file(patchedCompilerJar)
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(
            if (compilerOverlay.get()) "--overlay" else "--compiler",
            compilerRuntimeJar.get().absolutePath,
            patchedCompilerJar.get().asFile.absolutePath
        )
    })
}
val filteredLuajppJar = tasks.register<Jar>("filteredLuajppJar") {
    dependsOn(patchLuajppRuntime)
    archiveFileName.set("luajpp_nocglib_without_luajava.jar")
    destinationDirectory.set(layout.buildDirectory.dir("filtered-libs"))
    from(patchedRuntimeJar.map { zipTree(it.asFile) }) {
        exclude(runtimeTakeoverExcludes)
    }
}

val verifyRuntimeTakeover = tasks.register("verifyRuntimeTakeover") {
    group = "verification"
    description = "Check source takeover registry and actual filtered JAR class entries (not ABI compatibility)."
    dependsOn(filteredLuajppJar)
    val sourceRoot = layout.projectDirectory.dir("src/main").asFile
    val sources = fileTree(sourceRoot) { include("java/**/*.java", "java/**/*.kt", "kotlin/**/*.kt") }
    val filteredArchive = filteredLuajppJar.flatMap { it.archiveFile }
    val registeredClasses = runtimeTakeoverClasses
    inputs.files(sources).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(runtimeBaseJar).withPathSensitivity(PathSensitivity.NONE)
    inputs.file(filteredArchive).withPathSensitivity(PathSensitivity.NONE)
    inputs.property("runtimeTakeoverClasses", registeredClasses.sorted())
    doLast {
        fun classEntries(jar: File): Set<String> = ZipFile(jar).use { zip ->
            zip.entries().asSequence().map { it.name }.filter { it.endsWith(".class") }.toSet()
        }
        fun classOwner(entry: String) = entry.removeSuffix(".class").substringBefore('$')
        val sourceClasses = sources.files.map { source ->
            source.relativeTo(sourceRoot).invariantSeparatorsPath.substringAfter('/')
                .substringBeforeLast('.')
        }.toSet()
        val original = classEntries(runtimeBaseJar.asFile)
        val filtered = classEntries(filteredArchive.get().asFile)
        val missingSources = registeredClasses - sourceClasses
        check(missingSources.isEmpty()) { "Takeover entries without source files: $missingSources" }
        val unregistered = original.map(::classOwner).toSet().intersect(sourceClasses) - registeredClasses
        check(unregistered.isEmpty()) { "Source/JAR collisions missing from runtimeTakeoverClasses: $unregistered" }
        val expected = original.filterNot { classOwner(it) in registeredClasses }.toSet()
        check(filtered == expected) {
            "Filtered JAR mismatch; unexpected=${filtered - expected}, missing=${expected - filtered}"
        }
        logger.lifecycle("Runtime takeover verified: ${registeredClasses.size} source families; ${original.size - filtered.size} JAR classes removed. No ABI guarantee implied.")
    }
}

// Fail every normal build/check, not just the explicit CI verification command.
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyRuntimeTakeover)
}

// Never clean a shared temp root. Only this test invocation owns the generated child.
val scratchRoot = providers.environmentVariable("NELUAJ_TEST_TEMP").orNull
    ?.takeIf { it.isNotBlank() }?.let { file(it) } ?: layout.buildDirectory.dir("test-scratch").get().asFile
val scratchRun = scratchRoot.resolve("neluaj-ide-${UUID.randomUUID()}")
val cleanTestScratch = tasks.register<Delete>("cleanTestScratch") { delete(scratchRun) }

// The legacy Luaj++ JAR omits StackMapTable entries; ART accepts its DEX output,
// while the desktop JVM used for local unit tests requires verification to be disabled.
tasks.withType<Test>().configureEach {
    val scratch = scratchRun.resolve(name)
    doFirst {
        check(scratch.mkdirs() || scratch.isDirectory) { "Cannot create $scratch" }
        (this as Test).systemProperty("java.io.tmpdir", scratch.absolutePath)
    }
    finalizedBy(cleanTestScratch)
    jvmArgs("-noverify")
    inputs.file(runtimeBaseJar).withPathSensitivity(PathSensitivity.NONE)
    systemProperty("neluaj.luaRuntimeBaseline", runtimeBaseJar.asFile.absolutePath)
    systemProperty("neluaj.luaRuntimeTakeovers", runtimeTakeoverClasses.sorted().joinToString(","))
}

dependencies {
    for (ide in ideBuildTypes) {
        add("${ide}Implementation", project(":language"))
        add("${ide}Implementation", project(":host-contract"))
        add("${ide}Implementation", project(":workspace-core"))
        add("${ide}Implementation", project(":application-frontend"))
    }
    if (embeddedRunner) {
        add("debugImplementation", project(":embedded-runner"))
    }
    if (isolationProbe) add("ideProbeImplementation", project(":probe-direct"))
    val editorCore = "io.github.rosemoe:editor:0.24.7"
    add("debugImplementation", editorCore)
    add("releaseImplementation", editorCore)
    if (soraProbe) add("ideProbeImplementation", editorCore)
    runtimePatchClasspath(libs.asm.tree)
    implementation(fileTree("libs") {
        include("*.jar")
        exclude("luajpp_nocglib.jar")
    })
    implementation(files(filteredLuajppJar))
    //implementation(libs.kotlin.reflect)
    //implementation("me.jahnen.libaums:core:0.10.0")
    //implementation("me.jahnen.libaums:httpserver:0.6.2")
    //implementation("io.github.beseting:NesEmulator:1.0.1")
    //implementation("net.gotev:speech:1.6.2")

    testImplementation(libs.junit)
    testImplementation(project(path = ":workspace-core", configuration = "mutationFixtureElements"))
    testImplementation(libs.json)
    testImplementation(libs.asm.tree)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.espresso.core)

    //AndroidX
    implementation(libs.appcompat)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.collection)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.coordinatorlayout)
    implementation(libs.androidx.core)
    implementation(libs.androidx.customview)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.drawerlayout)
    implementation(libs.androidx.draganddrop)
    implementation(libs.androidx.dynamicanimation)
    implementation(libs.androidx.emoji2)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.gridlayout)
    //implementation(libs.androidx.legacy.support.core.ui)
    //implementation(libs.androidx.legacy.support.core.utils)
    implementation(libs.androidx.lifecycle.common)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.navigation.common)
    implementation(libs.androidx.navigation.fragment)
    implementation(libs.androidx.navigation.runtime)
    implementation(libs.androidx.navigation.ui)
    implementation(libs.androidx.palette)
    implementation(libs.androidx.preference)
    implementation(libs.androidx.startup.runtime)
    implementation(libs.androidx.swiperefreshlayout)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.transition)
    implementation(libs.androidx.viewpager)
    implementation(libs.androidx.viewpager2)
    implementation(libs.androidx.window)

    //Material
    implementation(libs.material)
    implementation(libs.collapsingtoolbarlayout.subtitle)

    //Zip4J
    implementation(libs.zip4j)

    //Okhttp
    implementation(libs.okhttp)
    implementation(libs.nanohttpd)

    //lottie
    implementation(libs.lottie)

    //recycler anime
    implementation(libs.recyclerview.animators)

    //zhanghai
    implementation(libs.library)

    implementation(libs.coil)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coil.svg)
    implementation(libs.coil.gif)
}
