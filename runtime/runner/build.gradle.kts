plugins { id("com.android.library") }

// Only registered for the opt-in Debug host. Share the standalone activity implementation.
android {
    namespace = "com.nekolaska.embedded"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets["main"].java.apply {
        srcDir("../../runtime/runner-shared/src/main/java")
        srcDir("../../runtime/host/src/androidx/java")
        for (part in listOf("host", "layout", "ui", "platform")) srcDir("../../runtime/host/src/android/java/com/nekolaska/$part")
    }
}

java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }

// The local embedded archive omits the editor's contract classes at assembly.
// Only a pinned, externally supplied full archive needs the compatibility filter.
val hostFiles = configurations.dependencyScope("hostFiles")
val host = configurations.resolvable("host") {
    extendsFrom(hostFiles.get())
    isTransitive = false
}
val supplied = providers.gradleProperty("neluaHostJar").orNull?.let { rootProject.file(it) }
    ?.takeUnless { it == rootProject.file("runtime/android/build/libs/nelua-host.jar") }
val embeddedRuntime = if (supplied == null) files(host) else files(
    tasks.register<Jar>("embeddedRunnerRuntime") {
        archiveFileName.set("nelua-embedded-runtime.jar")
        from(zipTree(requireNotNull(supplied))) {
            exclude("com/nekolaska/rules/**", "com/nekolaska/layout/**", "META-INF/MANIFEST.MF")
        }
    }
)
dependencies {
    // Resolve the same support stack as the standalone Material host, even for isolated tests.
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.recyclerview)
    implementation("org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlin.get()}")
    configurations.named("implementation") {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk7")
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk8")
    }
    constraints {
        implementation(libs.androidx.constraintlayout)
        implementation(libs.androidx.transition)
    }
    implementation(libs.appcompat)
    implementation(libs.material)
    api(project(":project-config"))
    if (supplied == null) hostFiles(project(path = ":runtime-android", configuration = "embeddedHost"))
    implementation(project(":host-contract"))
    implementation(project(":language"))
    implementation(project(":phone-build"))
    implementation(project(":resource-linker"))
    implementation(project(":phone-compiler"))
    compileOnly(embeddedRuntime)
    runtimeOnly(embeddedRuntime)
    testImplementation(libs.junit)
}
