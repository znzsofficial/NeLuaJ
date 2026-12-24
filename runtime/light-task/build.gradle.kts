plugins { alias(libs.plugins.kotlinJvm) }

// Standalone resumable execution. No desktop emitter, ASM or VM dependency.
// The host supplies TaskScope once, including in the Android probe.
kotlin { jvmToolchain(17) }
dependencies {
    implementation(project(":language"))
    implementation(project(":application-frontend"))
    compileOnly(project(":runtime-async"))
}
