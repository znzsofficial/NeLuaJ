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
    sourceSets["main"].java.srcDirs("../nelua-runner/src/main/java", "../runtime-host/src/android/java")
}

java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }

dependencies {
    implementation(project(":language"))
    compileOnly(files(rootProject.file(providers.gradleProperty("neluaHostJar").get())))
}
