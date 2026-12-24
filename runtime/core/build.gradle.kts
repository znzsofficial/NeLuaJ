plugins {
    `java-library`
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

sourceSets.main {
    java.srcDir("src/jvm/java")
    resources.srcDir("src/jvm/resources")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

dependencies {
    implementation(project(":host-contract"))
    testImplementation(libs.junit)
}

// The fixture must be invisible to the test runner's own class loader.
val isolated = sourceSets.create("isolated")
tasks.test {
    dependsOn(isolated.classesTaskName)
    systemProperty("fixture.classes", isolated.output.classesDirs.singleFile.absolutePath)
}
