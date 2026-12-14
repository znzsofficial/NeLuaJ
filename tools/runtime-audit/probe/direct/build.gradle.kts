plugins { id("com.android.library") }

android {
    namespace = "com.nekolaska.ideprobe.direct"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 26 }
}

dependencies { implementation(project(":probe-leaf")) }
