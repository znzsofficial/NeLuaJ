import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.kotlinAndroid)
}

// Derive names from the SDK used to compile this IDE. Only the names go into assets.
val bootJars = androidComponents.sdkComponents.bootClasspath
val apiNames = layout.buildDirectory.file("generated/platform-names/sdk-classes.txt")
val platformNames = tasks.register("platformNames") {
    inputs.files(bootJars)
    outputs.file(apiNames)
    doLast {
        val jar = bootJars.get().single { it.asFile.name == "android.jar" }.asFile
        val names = ZipFile(jar).use { zip ->
            zip.entries().asSequence().map { it.name }
                .filter { it.endsWith(".class") && !it.startsWith("META-INF/") }
                .map { it.removeSuffix(".class").replace('/', '.') }
                .sorted().toList()
        }
        check("android.view.View" in names)
        apiNames.get().asFile.writeText(names.joinToString("\n"))
    }
}

// Sync also removes the previous notice when switching back to a VM-only build.
val hybrid = gradle.extra["neluaFullIde"] as Boolean
val stageReference = tasks.register<Sync>("stageReference") {
    from(platformNames)
    from("../../docs/ai/NELUA.md")
    from("../../docs/ai/api.json") { rename { "nelua-api.json" } }
    inputs.property("hybrid", hybrid)
    if (hybrid) {
        val d8 = providers.gradleProperty("neluaPhoneD8").orNull
        require(d8 != null && rootProject.file(d8).isFile) { "Supply -PneluaPhoneD8=<upstream r8lib.jar>" }
        val jar = rootProject.file(d8)
        from(zipTree(jar)) {
            include("LICENSE")
            rename { "D8-LICENSE.txt" }
        }
        doFirst {
            ZipFile(jar).use { zip ->
                require((zip.getEntry("LICENSE")?.size ?: 0L) > 0L) { "Missing or empty LICENSE in $jar" }
            }
        }
    }
    into(layout.buildDirectory.dir("generated/reference"))
}

// These source roots share the host R namespace and Kotlin internal declarations.
// Each root has a single owner. Neither IDE assembles a source subset from the other.
android {
    // Sign the IDE outside Gradle. Its empty Runtime template is always unsigned.
    namespace = "github.znzsofficial.neluaj"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildFeatures { buildConfig = true }
    packaging.resources.excludes.add("META-INF/nelua.phone")
    defaultConfig {
        applicationId = "github.znzsofficial.neluaj.next"
        versionCode = 1
        versionName = "native-preview"
        minSdk = 26
        targetSdk = 34
        buildConfigField("boolean", "NELUA_EMBEDDED", "true")
    }
    sourceSets["main"].apply {
        java.directories.addAll(listOf("../../ide/editor/src/main/java", "../../ide/editor/src/android/java",
            "../../ide/workspace/src/main/java", "../../ide/sora/src/main/java"))
        res.directories.add("../../ide/content/src/main/res")
        assets.directories.add("../../ide/content/src/main/assets")
        assets.directories.add("../../ide/sora/src/main/assets")
        assets.directories.add(layout.buildDirectory.dir("generated/reference").get().asFile.absolutePath)
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isReturnDefaultValues = true
}
kotlin { jvmToolchain(17) }
tasks.named("preBuild").configure { dependsOn(stageReference) }

// assembleRelease remains available to exercise the VM fallback in CI.
// A candidate is always the complete IDE and never signs, publishes or downloads D8.
tasks.register("assembleCandidate") {
    group = "build"
    description = "Assemble the unsigned full IDE for local candidate review."
    if (hybrid) {
        dependsOn("assembleRelease")
    } else {
        doLast { error("Full IDE requires -PneluaPhoneD8=<pinned r8lib.jar>. VM builds are internal tests only.") }
    }
}

dependencies {
    implementation(project(":language"))
    implementation(project(":workspace-core"))
    implementation(project(":host-contract"))
    implementation(project(":application-frontend"))
    implementation(project(":embedded-runner"))
    implementation(project(":pack-ui"))
    implementation("io.github.rosemoe:editor:0.24.7")
    implementation(libs.androidx.activity)
    implementation(libs.androidx.core)
    implementation(libs.androidx.drawerlayout)
    implementation(libs.androidx.lifecycle.runtime)
    constraints {
        // Match the AndroidX versions already used by the main app and Material.
        implementation(libs.androidx.constraintlayout)
        implementation(libs.androidx.recyclerview)
        implementation(libs.androidx.transition)
    }
    implementation(libs.appcompat)
    implementation(libs.androidx.recyclerview)
    implementation(libs.material)
    testImplementation(libs.junit)
    testImplementation(project(":phone-compiler"))
    testImplementation(libs.json)
}

// The phone integration test loads the paired VM bytecode (Java 21 before D8).
val hostTestLauncher = extensions.getByType<JavaToolchainService>().launcherFor {
    languageVersion.set(JavaLanguageVersion.of(21))
}
tasks.withType<Test>().configureEach {
    javaLauncher.set(hostTestLauncher)
    inputs.dir(rootProject.file("samples/lua-cards/phone"))
    inputs.dir(rootProject.file("samples/lua-cards/mixed"))
    providers.gradleProperty("neluaDeckLibs").orNull?.let {
        val folder = rootProject.file(it)
        inputs.files(folder.resolve("commons-csv-1.10.0.jar"), folder.resolve("circleimageview-3.1.0.aar"))
        systemProperty("neluaDeckLibs", folder.absolutePath)
    }
    inputs.dir(rootProject.file("ide/content/src/main/assets/res/doc"))
    inputs.file(rootProject.file("docs/ai/api.json"))
    inputs.dir(rootProject.file("ide/content/src/main/assets/templates/nelua"))
    inputs.file(rootProject.file("samples/lua-cards/src/main/data/cards.tsv"))
}
