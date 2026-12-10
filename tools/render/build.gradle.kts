import org.jetbrains.compose.ExperimentalComposeLibrary

plugins {
    kotlin("jvm") version "2.0.21"
    kotlin("plugin.serialization") version "2.0.21"
    id("org.jetbrains.compose") version "1.7.3"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
}

// 描画するアプリのソース。既定はこのリポジトリ自身（tools/render の2つ上）。
val appRoot: String = (findProperty("appRoot") as String?) ?: rootDir.resolve("../..").canonicalPath

kotlin {
    jvmToolchain(21)
    sourceSets["main"].kotlin.srcDir("$appRoot/app/src/main/java")
    sourceSets["main"].kotlin.exclude("com/cardforge/MainActivity.kt")
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    @OptIn(ExperimentalComposeLibrary::class)
    implementation(compose.uiTest)
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
}

tasks.register<JavaExec>("render") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("render.MainKt")
    workingDir = layout.buildDirectory.dir("run").get().asFile.also { it.mkdirs() }
    args = ((project.findProperty("shots") as String?) ?: "").split(",").filter { it.isNotBlank() }
    systemProperty("java.awt.headless", "true")
    systemProperty("render.out", (project.findProperty("out") as String?) ?: "shots")
}
