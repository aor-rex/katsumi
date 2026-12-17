// Standalone, pure-JVM parser evaluation gate for Katsumi M3.
//
// No Android Gradle Plugin, no Android SDK / ANDROID_HOME, no emulator and no
// network calls at run time: JDK 17 + this build script + parser-core sources.
// The shared Katsumi parser wrapper is compiled from ../parser-core so the gate
// exercises exactly the code the Android app ships.
//
//   ./gradlew -p parser-eval parserEval [-Pcorpus=<path>]
//
// -Pcorpus is resolved relative to the current working directory when the
// command is run from the repository root (see docs/parser-eval.md).

plugins {
    kotlin("jvm") version "2.2.21"
}

dependencies {
    // GraalJS: pure-JVM JavaScript engine (x86_64 and aarch64, JDK 17).
    // quickjs-jvm 0.9.2 ships x86_64 native libraries only, so it cannot run
    // this gate on aarch64 machines; the Android app itself uses
    // app.cash.quickjs:quickjs-android on device.
    implementation("org.graalvm.js:js-language:23.1.2")
}

kotlin {
    jvmToolchain(17)
    sourceSets {
        named("main") {
            kotlin.srcDir("../parser-core/src/main/kotlin")
            resources.srcDir("../parser-core/src/main/resources")
        }
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

val repoRoot = layout.projectDirectory.dir("..").asFile

tasks.register<JavaExec>("parserEval") {
    group = "verification"
    description = "Headless parser evaluation gate (JDK 17 only; exits non-zero on any failing row)"
    mainClass.set("dev.katsumi.parsereval.MainKt")
    classpath = sourceSets["main"].runtimeClasspath
    workingDir = repoRoot
    systemProperty("polyglot.engine.WarnInterpreterOnly", "false")
    val corpusArg = (project.findProperty("corpus") as String?)?.takeIf { it.isNotBlank() }
    args = if (corpusArg != null) listOf("--corpus=$corpusArg") else emptyList()
}
