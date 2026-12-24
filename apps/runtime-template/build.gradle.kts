import com.android.build.api.artifact.SingleArtifact

plugins { alias(libs.plugins.androidApplication) }

// Empty release shell only. Never stage project sources, test assets or IDE dependencies.
android {
    namespace = "com.nekolaska.bundle"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.nekolaska.nelua.standalone"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "experiment"
        manifestPlaceholders["pageTheme"] = "@android:style/Theme.Material.Light.NoActionBar"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    val host = "../../runtime/host/src/android/java/com/nekolaska"
    sourceSets["main"].apply {
        for (part in listOf("config", "host", "layout", "ui")) java.srcDir("$host/$part")
        assets.setSrcDirs(emptyList<String>())
    }
    buildTypes {
        for (profile in listOf("androidx", "material")) create(profile) {
            initWith(getByName("release"))
            matchingFallbacks.add("release")
            manifestPlaceholders["pageTheme"] = if (profile == "material")
                "@style/Theme.Material3.DayNight.NoActionBar" else "@style/Theme.AppCompat.DayNight.NoActionBar"
        }
    }
    for (profile in listOf("release", "debug")) sourceSets[profile].java.srcDir("$host/platform")
    for (profile in listOf("androidx", "material")) sourceSets[profile].java.apply {
        srcDir("src/support/java")
        srcDir("../../runtime/host/src/androidx/java")
    }
}
dependencies {
    implementation(project(path = ":runtime-android", configuration = "androidHost"))
    for (profile in listOf("androidx", "material")) {
        // Match the embedded runner's resolved Android support libraries.
        add("${profile}Implementation", libs.androidx.core)
        add("${profile}Implementation", libs.androidx.activity)
        add("${profile}Implementation", libs.androidx.lifecycle.runtime)
        add("${profile}Implementation", "org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlin.get()}")
        configurations.named("${profile}Implementation") {
            // Both compatibility JARs are folded into the selected stdlib.
            exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk7")
            exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk8")
        }
        add("${profile}Implementation", libs.appcompat)
        add("${profile}Implementation", libs.androidx.recyclerview)
    }
    add("materialImplementation", libs.material)
    constraints {
        add("materialImplementation", libs.androidx.constraintlayout)
        add("materialImplementation", libs.androidx.transition)
    }
}
val shell = configurations.consumable("phoneTemplate")
androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    artifacts.add(shell.name, variant.artifacts.get(SingleArtifact.APK))
}
for (profile in listOf("androidx", "material")) {
    val artifact = configurations.consumable("${profile}Template")
    androidComponents.onVariants(androidComponents.selector().withBuildType(profile)) { variant ->
        artifacts.add(artifact.name, variant.artifacts.get(SingleArtifact.APK))
    }
}
