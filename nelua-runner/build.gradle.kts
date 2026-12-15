plugins { alias(libs.plugins.androidApplication) }

android {
    namespace = "com.nekolaska.runner"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.nekolaska.nelua.runner"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "experiment"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets["main"].apply {
        java.srcDir("../runtime-host/src/android/java")
        java.srcDir("../language/src/main/java")
    }
}
dependencies { implementation(files(rootProject.file(providers.gradleProperty("neluaHostJar").get()))) }
