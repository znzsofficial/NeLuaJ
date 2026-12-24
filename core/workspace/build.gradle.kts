plugins { alias(libs.plugins.kotlinJvm) }

kotlin {
    jvmToolchain(17)
    sourceSets.main { kotlin.srcDir("src/main/java") }
    sourceSets.test { kotlin.srcDir("src/test/java") }
}

dependencies {
    // Android supplies org.json. Keep its desktop implementation off the APK classpath.
    compileOnly(libs.json)
    testImplementation(libs.json)
    testImplementation(libs.junit)
}

// Only the host's integration tests need fault injection. Never export this
// hook through the production ABI or include test classes in either APK.
val mutationFixture = tasks.register<Jar>("mutationFixture") {
    archiveClassifier.set("mutation-fixture")
    from(sourceSets.test.get().output)
    include("com/nekolaska/io/MutationTestHook.class")
}
val fixtureElements = configurations.consumable("mutationFixtureElements")
artifacts.add(fixtureElements.name, mutationFixture)
