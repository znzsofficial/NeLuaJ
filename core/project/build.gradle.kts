plugins { id("com.android.library") }

// One Android config reader for the IDE, embedded runtime and packager.
android {
    namespace = "com.nekolaska.config"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets["main"].java.srcDir("../../runtime/host/src/android/java/com/nekolaska/config")
}
dependencies { api(project(":host-contract")) }
