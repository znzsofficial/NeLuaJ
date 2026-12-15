plugins { alias(libs.plugins.kotlinJvm) }

// The IDE consumes only the platform-neutral part. No VM, ASM or desktop toolchain.
kotlin {
    jvmToolchain(17)
    sourceSets.main {
        kotlin.srcDir("../compiler/src/main/kotlin")
        kotlin.include("**/CompilerInput.kt", "**/ProgramMetadata.kt", "**/SuspensionLiveness.kt",
            "**/LuaLocalLowering.kt")
    }
}
dependencies { implementation(project(":language")) }
