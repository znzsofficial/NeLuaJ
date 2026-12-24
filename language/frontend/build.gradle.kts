plugins {
    alias(libs.plugins.kotlinJvm)
}

kotlin {
    jvmToolchain(17)
    sourceSets.main { kotlin.srcDir("src/lexer/kotlin") }
}

tasks.test { inputs.files("../../docs/manual/language.md", "../../docs/manual/layout-reference.md", "../../docs/ai/NELUA.md") }

dependencies {
    testImplementation(libs.junit)
}
