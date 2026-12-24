plugins { `java-library` }

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
    targetCompatibility = JavaVersion.VERSION_17
}
tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
    options.encoding = "UTF-8"
}
dependencies {
    implementation(project(":host-contract"))
    implementation(project(":language"))
    implementation(project(":application-frontend"))
    implementation("org.ow2.asm:asm:${libs.versions.asm.get()}")
    compileOnly(project(path = ":runtime-android", configuration = "androidHost"))
}

// The desktop compiler stays independent of D8. The phone bridge is compiled
// once for both the Android probe and Builder, against a locally supplied SDK.
val d8Jar = providers.gradleProperty("neluaPhoneD8").map { rootProject.file(it) }
val markerScope = configurations.dependencyScope("markerScope")
val markerFiles = configurations.resolvable("markerFiles") { extendsFrom(markerScope.get()) }
val dex = sourceSets.create("dex") {
    compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath
}
dependencies {
    add(dex.compileOnlyConfigurationName, project(":phone-compiler"))
    add(markerScope.name, project(path = ":phone-compiler", configuration = "pairMarker"))
    if (d8Jar.isPresent) add(dex.compileOnlyConfigurationName, files(d8Jar))
}
tasks.named<JavaCompile>(dex.compileJavaTaskName) {
    doFirst { require(d8Jar.orNull?.isFile == true) { "Supply -PneluaPhoneD8=<local d8.jar>" } }
}
val builderJar = tasks.register<Jar>("builderJar") {
    archiveFileName.set("nelua-class-builder.jar")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    duplicatesStrategy = DuplicatesStrategy.FAIL
    from(sourceSets.main.get().output, dex.output)
    from(markerFiles) { into("META-INF") }
}
val androidClassCompiler = configurations.consumable("androidClassCompiler")
artifacts.add(androidClassCompiler.name, builderJar)
