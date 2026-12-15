plugins { `java-library` }

java { toolchain.languageVersion.set(JavaLanguageVersion.of(21)) }

dependencies {
    api(project(":runtime-async"))
    api(project(":runtime-core"))
    testImplementation(libs.junit)
}

sourceSets.named("test") { java.srcDir("src/probe/java") }

// Exercise the same packaged modules as Android. No compiler dependency in the host JAR.
tasks.processTestResources {
    dependsOn(":compiler:compileCards")
    from(rootProject.layout.projectDirectory.dir("compiler/build/cards")) { into("cards") }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}
