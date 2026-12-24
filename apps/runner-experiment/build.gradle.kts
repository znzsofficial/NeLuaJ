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
        java.srcDir("../../runtime/runner-shared/src/main/java")
        java.srcDir("../../runtime/host/src/android/java")
    }
}
dependencies {
    val host = rootProject.file(providers.gradleProperty("neluaHostJar").get())
    if (host == rootProject.file("runtime/android/build/libs/nelua-host.jar"))
        implementation(project(path = ":runtime-android", configuration = "androidHost"))
    else implementation(files(host))
    implementation(project(":language"))
    implementation(project(":phone-build"))
    implementation(project(":resource-linker"))
}
