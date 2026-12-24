import java.util.zip.ZipFile

plugins {
    id("com.android.library")
    alias(libs.plugins.kotlinAndroid)
}

val templates = mapOf("phone" to "nelua-template.apk", "androidx" to "nelua-androidx.apk",
    "material" to "nelua-material.apk").map { (variant, asset) ->
    val shell = configurations.dependencyScope("${variant}Shell")
    val apkDir = configurations.resolvable("${variant}ApkDir") { extendsFrom(shell.get()) }
    dependencies.add(shell.name, project.dependencies.project(mapOf("path" to ":runtime-template",
        "configuration" to "${variant}Template")))
    asset to files(apkDir).asFileTree.matching { include("*.apk") }
}
val staged = layout.buildDirectory.dir("generated/template")
val stageTemplate = tasks.register<Sync>("stageTemplate") {
    for ((asset, template) in templates) from(template) { rename { asset } }
    into(staged)
    doFirst {
        // AGP contributes these for AndroidX. PhonePack removes them with the
        // original asset directory before adding the immutable project snapshot.
        val baseline = setOf("assets/dexopt/baseline.prof", "assets/dexopt/baseline.profm")
        for ((asset, template) in templates) ZipFile(template.singleFile).use { zip ->
            require(zip.entries().asSequence().none { it.name.startsWith("assets/") &&
                (asset == "nelua-template.apk" || it.name !in baseline) }) {
                "Runtime template contains project assets"
            }
            val marker = "META-INF/nelua.runtime"
            val contract = zip.getInputStream(requireNotNull(zip.getEntry(marker))).bufferedReader().use { it.readText() }
            require(contract.trimEnd() == "nelua-1") { "Unexpected Runtime contract" }
        }
    }
}
android {
    namespace = "com.nekolaska.pack"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets["main"].apply {
        assets.srcDir(staged.get().asFile)
    }
}
kotlin { jvmToolchain(17) }
tasks.named("preBuild").configure { dependsOn(stageTemplate) }
tasks.withType<Test>().configureEach {
    dependsOn(stageTemplate)
    inputs.dir(staged)
    systemProperty("nelua.templates", staged.get().asFile.absolutePath)
}
dependencies {
    implementation(project(":project-config"))
    implementation(project(":host-contract"))
    implementation(project(":phone-build"))
    implementation(project(":language"))
    implementation(project(":resource-linker"))
    implementation("com.android.tools.build:apksig:9.5.3")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.80.2")
    implementation(libs.androidx.activity)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.core)
    implementation(libs.material)
    // Keep Material's transitive versions aligned with the hosting IDE.
    constraints {
        implementation(libs.appcompat)
        implementation(libs.androidx.constraintlayout)
        implementation(libs.androidx.recyclerview)
        implementation(libs.androidx.transition)
    }
    testImplementation(libs.junit)
    testImplementation(libs.json)
}
