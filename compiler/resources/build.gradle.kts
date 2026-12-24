plugins {
    `java-library`
    alias(libs.plugins.kotlinJvm)
}

kotlin { jvmToolchain(17) }

dependencies {
    api(files(rootProject.file("ide/packager/libs/ARSCLib-1.4.0.jar")))
    implementation(project(":language"))
    testImplementation(libs.junit)
}
