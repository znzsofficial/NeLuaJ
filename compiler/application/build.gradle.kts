plugins { alias(libs.plugins.kotlinJvm) }

// The IDE consumes only the platform-neutral part. No VM, ASM or desktop toolchain.
kotlin { jvmToolchain(17) }
dependencies { implementation(project(":language")) }
