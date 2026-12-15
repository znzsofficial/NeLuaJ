plugins {
    alias(libs.plugins.androidApplication)
}

val fixtures = rootProject.layout.projectDirectory.dir("compiler/build/art-fixtures")
// Use only the compiler's stackless interpreter alongside the portable JVM 17 front end.
// No Android Kotlin compilation, desktop Java backends, ASM or second VM in this APK.
val lightTaskJar = tasks.register<Jar>("lightTaskJar") {
    dependsOn(":compiler:compileKotlin")
    archiveFileName.set("light-task.jar")
    destinationDirectory.set(layout.buildDirectory.dir("probe-inputs"))
    from(rootProject.file("compiler/build/classes/kotlin/main")) {
        include("com/nekolaska/compiler/LightTask*.class")
    }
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
    sourceSets["main"].java.srcDir("../../../runtime-host/src/android/java")
    sourceSets["main"].java.srcDir(fixtures.dir("android"))
    buildTypes {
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

tasks.named("preBuild").configure { dependsOn(":compiler:generateArtFixtures") }

dependencies {
    implementation(project(":language"))
    implementation(project(":application-frontend"))
    implementation("org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlin.get()}")
    implementation(files(lightTaskJar))
    implementation(files(fixtures.file("dynamic.jar")).builtBy(":compiler:generateArtFixtures"))
    implementation(files(rootProject.file(providers.gradleProperty("neluaProbeJar").get())))
}
