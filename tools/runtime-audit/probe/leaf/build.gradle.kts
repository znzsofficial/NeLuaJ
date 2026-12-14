plugins { id("com.android.library") }

android {
    namespace = "com.nekolaska.ideprobe.leaf"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 26 }
}
