plugins { `java-library` }

java { toolchain.languageVersion.set(JavaLanguageVersion.of(21)) }

dependencies {
    api(project(":host-contract"))
    api(project(":runtime-async"))
    api(project(":runtime-core"))
    testImplementation(project(":light-task"))
    testImplementation(libs.junit)
}

sourceSets.named("test") {
    java.srcDirs("src/probe/java", "src/light/java", "src/lightProbe/java")
}

val layoutReference = rootProject.layout.projectDirectory.file("docs/manual/layout-reference.md")
tasks.test { inputs.file(layoutReference) }

// Explicit maintenance operation. Normal tests compare the checked-in file without regenerating it.
tasks.register<JavaExec>("renderLayoutReference") {
    group = "documentation"
    description = "Render the developer layout reference from LayoutSpec and ResourceCatalog."
    classpath(sourceSets.test.get().runtimeClasspath)
    mainClass.set("com.nekolaska.layout.LayoutReference")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    args(layoutReference.asFile.absolutePath)
}

// Exercise the same packaged modules as Android. No compiler dependency in the host JAR.
tasks.processTestResources {
    dependsOn(":compiler:compileCards")
    from(rootProject.layout.projectDirectory.dir("compiler/vm/build/cards")) { into("cards") }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}
