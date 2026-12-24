plugins { alias(libs.plugins.kotlinJvm) }

// Build only the Android-compatible IR and emitter. The rewritten VM is supplied
// by each consumer. No desktop compiler, ASM, platform provider or host in the JAR.
kotlin {
    jvmToolchain(21)
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}
tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
    options.encoding = "UTF-8"
}
val hostScope = configurations.dependencyScope("hostScope")
val host = configurations.resolvable("host") { extendsFrom(hostScope.get()) }
val frontendScope = configurations.dependencyScope("frontendScope")
val frontendFiles = configurations.resolvable("frontendFiles") {
    extendsFrom(frontendScope.get())
    isTransitive = false
}
configurations.implementation { extendsFrom(frontendScope.get()) }
configurations.compileOnly { extendsFrom(hostScope.get()) }
dependencies {
    frontendScope(project(":language"))
    frontendScope(project(":application-frontend"))
    hostScope(project(path = ":runtime-android", configuration = "androidHost"))
}

extra["neluaPairRoot"] = rootProject.projectDir
extra["neluaPairHost"] = files(host)
apply(from = rootProject.file("gradle/nelua-phone-pair.gradle.kts"))

val pairMarker = configurations.consumable("pairMarker")
artifacts.add(pairMarker.name, layout.buildDirectory.file("generated/nelua-pair/META-INF/nelua.phone")) {
    builtBy("generateNeLuaPhonePair")
}

tasks.register<Jar>("builderJar") {
    archiveFileName.set("nelua-phone-builder.jar")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    from(sourceSets.main.get().output)
    from(tasks.named("generateNeLuaPhonePair")) { into("META-INF") }
    from(frontendFiles.flatMap { it.elements }.map { jars -> jars.map { zipTree(it.asFile) } }) {
        exclude("META-INF/MANIFEST.MF")
    }
}
