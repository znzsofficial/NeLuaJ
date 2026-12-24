pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        maven("https://mirrors.tuna.tsinghua.edu.cn")
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
@Suppress("UnstableApiUsage")
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // Central returns HTTP 403 for NanoHTTPD in the supported build environment.
        // Route its artifacts and parent POM exclusively; a later fallback does not
        // help once Gradle has selected Central from the module metadata.
        exclusiveContent {
            forRepository {
                maven("https://maven.aliyun.com/repository/central")
            }
            filter {
                includeGroup("org.nanohttpd")
                includeModule("org.sonatype.oss", "oss-parent")
            }
        }
        google()
        mavenCentral()
        maven("https://jitpack.io")
        maven("https://mirrors.tuna.tsinghua.edu.cn")
        maven("https://repo.eclipse.org/content/groups/releases/")
        maven("https://maven.aliyun.com/nexus/content/groups/public/")
        maven("https://maven.aliyun.com/nexus/content/repositories/jcenter")
    }
}

rootProject.name = "NeLuaJ+"
val legacy = providers.gradleProperty("neluaLegacy").orNull == "true" ||
    gradle.startParameter.taskNames.any { it.removePrefix(":").startsWith("app:") } ||
    providers.gradleProperty("ideIsolationProbe").orNull == "true"
if (legacy) {
    include(":app")
    project(":app").projectDir = file("legacy/app")
}
val nativeIde = providers.gradleProperty("neluaNativeIde").orNull?.toBooleanStrict() ?: !legacy
if (nativeIde || providers.gradleProperty("neluaEmbedded").orNull == "true") {
    include(":embedded-runner", ":project-config")
    if (nativeIde) include(":native-ide", ":pack-ui", ":runtime-template")
}
if (providers.gradleProperty("neluaHostJar").isPresent) {
    include(":lua-cards", ":nelua-runner")
    project(":lua-cards").projectDir = file("samples/lua-cards")
}
include(":application-frontend", ":language", ":runtime-core", ":compiler", ":runtime-async", ":runtime-host")
include(":runtime-android", ":phone-compiler", ":class-compiler", ":light-task")
include(":workspace-core", ":host-contract", ":phone-build", ":resource-linker")

// Select the phone toolchain once for both the compiler classpath and the IDE notices.
// The probe can supply its own D8 without enabling the IDE. No D8 keeps offline regression builds usable.
val fullIde = when (providers.gradleProperty("neluaHybridIde").orNull) {
    null -> nativeIde && providers.gradleProperty("neluaPhoneD8").isPresent
    "true" -> true
    "false" -> false
    else -> error("neluaHybridIde expects true or false")
}
gradle.extra["neluaFullIde"] = fullIde
if (fullIde || providers.gradleProperty("neluaEcj").isPresent) include(":java-compiler")
// The isolated Activity consumes the already rewritten classes, never the desktop VM JAR.
if (providers.gradleProperty("neluaProbeJar").isPresent) {
    include(":runtime-probe")
    project(":runtime-probe").projectDir = file("tests/runtime/android")
}

// The two local libraries are fixtures, never part of a normal IDE or runtime build.
if (providers.gradleProperty("ideIsolationProbe").orNull == "true") {
    for (name in listOf("direct", "leaf")) {
        val path = ":probe-$name"
        include(path)
        project(path).projectDir = file("tools/runtime-audit/probe/$name")
    }
}

// Preserve task paths for optional modules as well as the default build.
findProject(":native-ide")?.projectDir = file("apps/ide")
findProject(":runtime-template")?.projectDir = file("apps/runtime-template")
findProject(":pack-ui")?.projectDir = file("ide/packager")
findProject(":language")?.projectDir = file("language/frontend")
findProject(":application-frontend")?.projectDir = file("compiler/application")
findProject(":compiler")?.projectDir = file("compiler/vm")
findProject(":class-compiler")?.projectDir = file("compiler/jvm")
findProject(":java-compiler")?.projectDir = file("compiler/java")
findProject(":phone-compiler")?.projectDir = file("compiler/phone")
findProject(":phone-build")?.projectDir = file("compiler/android")
findProject(":resource-linker")?.projectDir = file("compiler/resources")
findProject(":runtime-core")?.projectDir = file("runtime/core")
findProject(":runtime-host")?.projectDir = file("runtime/host")
findProject(":runtime-android")?.projectDir = file("runtime/android")
findProject(":runtime-async")?.projectDir = file("runtime/async")
findProject(":light-task")?.projectDir = file("runtime/light-task")
findProject(":embedded-runner")?.projectDir = file("runtime/runner")
findProject(":nelua-runner")?.projectDir = file("apps/runner-experiment")
findProject(":workspace-core")?.projectDir = file("core/workspace")
findProject(":project-config")?.projectDir = file("core/project")
findProject(":host-contract")?.projectDir = file("core/host-contract")
