plugins { `java-library` }

dependencies { testImplementation(libs.junit) }

// Portable types shared by the editors, Java bridge and Android layout host.
// Keep this module independent of the VM, Android SDK and compiler.
java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
    options.encoding = "UTF-8"
}
