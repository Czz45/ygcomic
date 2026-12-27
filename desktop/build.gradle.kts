import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.JavaExec

plugins {
    kotlin("jvm") version "2.4.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.4.20"
    id("org.jetbrains.compose") version "1.13.0"
}

group = "com.yg.comic.desktop"
version = "0.1.0-preview"

repositories {
    google()
    mavenCentral()
}

val javafxVersion = "21.0.13"
val miuixVersion = "0.9.5-rc02"

dependencies {
    implementation(compose.desktop.currentOs)
    // Keep Miuix at the same version as the Android client.
    implementation("top.yukonga.miuix.kmp:miuix-ui-desktop:$miuixVersion")
    implementation("top.yukonga.miuix.kmp:miuix-preference-desktop:$miuixVersion")
    implementation("top.yukonga.miuix.kmp:miuix-window-desktop:$miuixVersion")
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.openjfx:javafx-base:$javafxVersion:win")
    implementation("org.openjfx:javafx-graphics:$javafxVersion:win")
    implementation("org.openjfx:javafx-media:$javafxVersion:win")
    testImplementation(kotlin("test"))
}

kotlin {
    jvmToolchain(21)
}

val repoRoot = rootDir.parentFile
val rustEngineDir = repoRoot.resolve("rust/source-engine")
val cargoExe = File(System.getProperty("user.home"), ".cargo/bin/cargo.exe")
val cargoExecutable = if (cargoExe.isFile) cargoExe.absolutePath else "cargo"
val rustTargetDir = (findProperty("yg.rustTargetDir") as String?)?.let(::file)
    ?: rustEngineDir.resolve("target")

val cargoBuildSourceEngine = tasks.register<Exec>("cargoBuildSourceEngine") {
    group = "rust"
    description = "Build the Rust source-engine as a Windows DLL for the desktop client"
    workingDir = rustEngineDir
    commandLine(cargoExecutable, "build", "--release")
    environment("CARGO_TARGET_DIR", rustTargetDir.absolutePath)
    inputs.files(
        fileTree(rustEngineDir.resolve("src")),
        rustEngineDir.resolve("Cargo.toml"),
    )
    outputs.file(rustTargetDir.resolve("release/source_engine.dll"))
}

val generatedResourcesDir = layout.buildDirectory.dir("generated/desktop-resources")

val copyNativeEngine = tasks.register<Copy>("copyNativeEngine") {
    group = "rust"
    description = "Copy source_engine.dll into desktop resources"
    dependsOn(cargoBuildSourceEngine)
    from(rustTargetDir.resolve("release/source_engine.dll"))
    into(generatedResourcesDir.map { it.dir("native") })
}

val copyBundledSources = tasks.register<Copy>("copyBundledSources") {
    group = "resources"
    description = "Reuse the Android app's bundled Legado book sources"
    from(repoRoot.resolve("app/src/main/assets/community_verified_sources.json"))
    into(generatedResourcesDir.map { it.dir("sources") })
    rename { "books.json" }
}

sourceSets.main {
    resources.srcDir(generatedResourcesDir)
}

tasks.named("processResources") {
    dependsOn(copyNativeEngine, copyBundledSources)
}

compose.desktop {
    application {
        mainClass = "com.yg.desktop.MainKt"
        jvmArgs += listOf("-Dfile.encoding=UTF-8")
    }
}

tasks.register<JavaExec>("smoke") {
    group = "verification"
    description = "Verify JNI engine loading and bundled sources without opening a window"
    dependsOn(tasks.named("classes"))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "com.yg.desktop.MainKt"
    args("--smoke")
}

tasks.register<JavaExec>("smokeSearch") {
    group = "verification"
    description = "Run an online search through the Rust engine without opening a window"
    dependsOn(tasks.named("classes"))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "com.yg.desktop.MainKt"
    args("--smoke", "--smoke-search", "斗罗大陆")
}