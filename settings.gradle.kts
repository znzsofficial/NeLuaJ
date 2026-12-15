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
if (providers.gradleProperty("neluaEmbedded").orNull == "true") {
    require(providers.gradleProperty("neluaHostJar").isPresent) {
        "Embedded Runner needs -PneluaHostJar pointing to the adapted Android host JAR"
    }
    include(":embedded-runner")
}
if (providers.gradleProperty("neluaHostJar").isPresent) {
    include(":lua-cards", ":nelua-runner")
    project(":lua-cards").projectDir = file("samples/lua-cards")
}
include(":app", ":application-frontend", ":language", ":runtime-core", ":compiler", ":runtime-async", ":runtime-host")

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
