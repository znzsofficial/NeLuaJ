plugins {
    alias(libs.plugins.kotlinJvm)
    application
}

application { mainClass.set("com.nekolaska.compiler.CompilerCli") }

kotlin { jvmToolchain(21) }

tasks.test {
    inputs.files(fileTree("../../ide/content/src/main/assets/templates/nelua/files") { include("*.lua.tpl") })
    inputs.dir("../../samples/lua-releases/phone/res/layout")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

dependencies {
    implementation(project(":language"))
    implementation(project(":application-frontend"))
    implementation(project(":phone-compiler"))
    implementation(project(":class-compiler"))
    implementation(project(":light-task"))
    implementation(project(":runtime-async"))
    implementation(project(":runtime-core"))
    implementation("org.ow2.asm:asm:${libs.versions.asm.get()}")
    testImplementation(libs.junit)
    testImplementation(project(":runtime-host"))
}

tasks.register<JavaExec>("generateArtFixtures") {
    group = "verification"
    description = "Emit fixed VM and JVM inputs for the isolated ART probe."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.nekolaska.compiler.EmitArtFixtures")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    val output = layout.buildDirectory.dir("art-fixtures")
    outputs.dir(output)
    args(output.get().asFile.absolutePath)
}

val cardSources = rootProject.layout.projectDirectory.dir("samples/lua-cards/src/main/assets")
val stagedCards = layout.buildDirectory.dir("cards-stage")
val compileCardSources = tasks.register<JavaExec>("compileCardSources") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.nekolaska.compiler.ApplicationCompiler")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    inputs.dir(cardSources).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(stagedCards)
    args(cardSources.asFile.absolutePath, stagedCards.get().asFile.absolutePath)
    if (providers.gradleProperty("neluaDirectCards").orNull == "true") args("--direct")
    val stage = stagedCards.get().asFile
    doFirst { stage.deleteRecursively() }
}

tasks.register<Sync>("compileCards") {
    group = "build"
    description = "Compile and link the bundled card modules via application IR."
    from(compileCardSources)
    into(layout.buildDirectory.dir("cards"))
}
