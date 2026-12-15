plugins {
    alias(libs.plugins.kotlinJvm)
}

kotlin { jvmToolchain(17) }

tasks.test { inputs.files("../docs/manual/language.md", "../docs/ai/NELUA.md") }

dependencies {
    testImplementation(libs.junit)
}
