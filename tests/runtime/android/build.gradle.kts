plugins {
    alias(libs.plugins.androidApplication)
}

val fixtures = rootProject.layout.projectDirectory.dir("compiler/vm/build/art-fixtures")
val host = rootProject.file(providers.gradleProperty("neluaProbeJar").get())
val localHost = host == rootProject.file("runtime/android/build/libs/nelua-host.jar")
val phoneD8 = providers.gradleProperty("neluaPhoneD8").orNull
// External ActivityBundle archives already include these. The production host
// stays free of probe code; add fixtures only in the test APK.
val probeFixtures = tasks.register<Sync>("stageProbeFixtures") {
    dependsOn(":compiler:generateArtFixtures")
    from(fixtures.file("GeneratedCases.java"))
    from("../art/DualPathChecks.java")
    from("../../../runtime/host/src/probe/java")
    into(layout.buildDirectory.dir("generated/probe-fixtures"))
}

android {
    namespace = "com.nekolaska.probe"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.nekolaska.nelua.runtimeprobe"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "probe"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets["main"].java.srcDir("../../../runtime/host/src/android/java")
    sourceSets["main"].java.srcDir(fixtures.dir("android"))
    sourceSets["main"].java.srcDirs("../../../runtime/host/src/light/java", "../../../runtime/host/src/lightProbe/java")
    if (localHost) sourceSets["main"].java.srcDir(layout.buildDirectory.dir("generated/probe-fixtures").get().asFile)
    buildTypes {
        if (phoneD8 != null) {
            create("phone") {
                initWith(getByName("debug"))
                applicationIdSuffix = ".phone"
            }
        }
        debug { isMinifyEnabled = false }
        create("minified") {
            initWith(getByName("debug"))
            isDebuggable = false
            isMinifyEnabled = true
            applicationIdSuffix = ".minified"
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "probe.pro")
        }
    }
}

if (phoneD8 != null) {
    check(localHost && file(phoneD8).isFile) { "Phone probe requires the repository host and a local D8 JAR" }
    dependencies.add("phoneImplementation", dependencies.project(mapOf("path" to ":class-compiler", "configuration" to "androidClassCompiler")))
    dependencies.add("phoneImplementation", "org.ow2.asm:asm:${libs.versions.asm.get()}")
    dependencies.add("phoneImplementation", project(":phone-compiler"))
    dependencies.add("phoneImplementation", files(phoneD8))
}

tasks.named("preBuild").configure {
    dependsOn(":compiler:generateArtFixtures")
    if (localHost) dependsOn(probeFixtures)
}

dependencies {
    implementation(project(":language"))
    implementation(project(":application-frontend"))
    implementation("org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlin.get()}")
    implementation(project(":light-task"))
    implementation(files(fixtures.file("dynamic.jar")).builtBy(":compiler:generateArtFixtures"))
    if (localHost) {
        implementation(project(path = ":runtime-android", configuration = "androidHost"))
        implementation(files(fixtures.file("cases.jar")).builtBy(":compiler:generateArtFixtures"))
    } else implementation(files(host))
}
