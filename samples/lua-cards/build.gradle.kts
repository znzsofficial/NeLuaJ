plugins { alias(libs.plugins.androidApplication) }

android {
    namespace = "com.nekolaska.cards"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.nekolaska.nelua.cards"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "sample"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
    sourceSets["main"].apply {
        java.srcDir("../../runtime/host/src/android/java")
        assets.setSrcDirs(listOf("src/main/data", rootProject.file("compiler/vm/build/cards")))
    }
    buildTypes {
        create("minified") {
            initWith(getByName("debug"))
            isDebuggable = false
            isMinifyEnabled = true
            applicationIdSuffix = ".minified"
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "cards.pro")
        }
        create("fixture") {
            initWith(getByName("minified"))
            applicationIdSuffix = ".fixture"
        }
    }
}

// Only compiled application modules enter the APK.
tasks.named("preBuild").configure { dependsOn(":compiler:compileCards") }

dependencies {
    implementation(files(rootProject.file(providers.gradleProperty("neluaHostJar").get())))
}
