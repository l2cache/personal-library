import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent
import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    java
    alias(libs.plugins.spring.boot)
}

group = "com.personallibrary"
version = "0.1.0"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

springBoot {
    // No build time in build-info.properties: it changed on every build, so the resources, the test classpath and with it
    // every test task were never up to date nor cacheable. Nothing reads the build time.
    buildInfo {
        excludes = setOf("time")
    }
}

dependencies {
    implementation(platform(SpringBootPlugin.BOM_COORDINATES))
    implementation(platform(libs.spring.ai.bom))
    implementation(platform(libs.spring.modulith.bom))
    implementation(platform(libs.testcontainers.bom))

    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-data-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.springframework.modulith:spring-modulith-starter-core")
    implementation("org.springframework.modulith:spring-modulith-starter-jdbc") // event publication registry
    implementation(libs.springdoc.openapi)
    implementation("org.springframework.ai:spring-ai-anthropic") // model adapters only, never the starters
    implementation("org.springframework.ai:spring-ai-openai")
    implementation("org.springframework.ai:spring-ai-systemone") // TypeSafe System One decision model
    implementation("com.samskivert:jmustache")
    implementation("org.snakeyaml:snakeyaml-engine:3.0.1")
    implementation(libs.pdfbox)
    implementation(libs.json.schema.validator)
    implementation("org.postgresql:postgresql") // large-object API in storage

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.springframework.modulith:spring-modulith-starter-test")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// The retrieval evaluation harness (src/eval): a source set of its own on top of the production classes, so nothing of
// production changes and nothing of the harness ships in the application. It is run by hand: `retrievalEval` is the
// evaluation (real keys, costs money), `retrievalEvalTest` the harness's own unit and integration tests (src/evalTest,
// stub vendors, Testcontainers). Neither task is part of `check`, `build` or `test`; `check` only compiles both source
// sets, so the harness cannot silently break against a change of production (documentation/retrieval/retrieval-evaluation.md).
val eval: SourceSet = sourceSets.create("eval") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations[eval.implementationConfigurationName].extendsFrom(configurations.implementation.get())
configurations[eval.runtimeOnlyConfigurationName].extendsFrom(configurations.runtimeOnly.get())

val evalTest: SourceSet = sourceSets.create("evalTest") {
    compileClasspath += eval.output + sourceSets.main.get().output + sourceSets.test.get().output
    runtimeClasspath += eval.output + sourceSets.main.get().output + sourceSets.test.get().output
}
configurations[evalTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[evalTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())

tasks.register<JavaExec>("retrievalEval") {
    description = "Retrieval-quality evaluation against an isolated copy of the database (manual; real keys, costs money)."
    group = "verification"
    classpath = eval.runtimeClasspath
    mainClass = "retrievaleval.EvalMain"
    // the whole corpus, every variant's vectors and the ranked lists are in memory: 4g by default, `-PevalXmx=8g` to change it
    maxHeapSize = (findProperty("evalXmx") as String?) ?: "4g"
    outputs.upToDateWhen { false }
}

tasks.register<Test>("retrievalEvalTest") {
    description = "Unit and integration tests of the evaluation harness (manual; stub vendors, needs Docker)."
    group = "verification"
    testClassesDirs = evalTest.output.classesDirs
    classpath = evalTest.runtimeClasspath
    useJUnitPlatform()
    maxParallelForks = 1
    outputs.cacheIf { false }
    outputs.upToDateWhen { false }
}

// Compiled with every check, never run.
tasks.check {
    dependsOn(tasks.named("compileEvalJava"), tasks.named("compileEvalTestJava"))
}

// Tests tagged "large" stream 200 MiB files and run in their own JVM with a small heap, proving that PDFs are never
// held in memory. The regular test task excludes them.
tasks.test {
    useJUnitPlatform {
        excludeTags("large", "live", "timing")
    }
    // Test classes are spread over several JVMs ("forks"), each with its own Postgres container (the static initializer of
    // AbstractIntegrationTest) and its own temporary cache directory; nothing else is shared between them. `-PtestForks=1`
    // runs them in one JVM again (a small machine, or to read one log). largeFileTest and timingTest stay single-fork.
    maxParallelForks = (findProperty("testForks") as String?)?.toInt() ?: 2
    // OpenApiSpecExportTest writes this file; declaring it as an output lets a cached run restore it for the UI's api:check.
    outputs.file(layout.buildDirectory.file("openapi.json"))
}

val largeFileTest = tasks.register<Test>("largeFileTest") {
    description = "Upload and download of files at the size limits under a 256 MB heap."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    maxHeapSize = "256m"
    useJUnitPlatform {
        includeTags("large")
    }
    // "mustRunAfter", not "shouldRunAfter": Gradle runs independent tasks of one project at the same time when the
    // configuration cache is on, and a soft ordering is dropped then. The 200 MiB test must never run next to the
    // other tests (it would take CPU, memory and disk from them, and a second Postgres container would be alive).
    mustRunAfter(tasks.test)
}

tasks.check {
    dependsOn(largeFileTest)
}

// PassageSearchTimingIT seeds 450,000 chunks and builds an HNSW index (6-9 minutes): on demand only, never part of
// `check`, never cached, own JVM.
val timingTest = tasks.register<Test>("timingTest") {
    description = "Passage-search timing on 450,000 chunks (slow; on demand)."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform {
        includeTags("timing")
    }
    outputs.cacheIf { false }
    outputs.upToDateWhen { false }
}

// The two synthetic books of the requirements end-to-end check, written to ../../personal-library-data/samples
// (override with -PsamplesDir=<dir>). On demand only; e2e.ps1 -Scenario requirements runs it first.
tasks.register<JavaExec>("generateSamplePdfs") {
    description = "Writes the two sample books of the requirements end-to-end check."
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "com.personallibrary.SamplePdfs"
    val target = (findProperty("samplesDir") as String?) ?: layout.projectDirectory.dir("../../personal-library-data/samples").asFile.path
    args(target)
    outputs.upToDateWhen { false }
}

tasks.jar {
    enabled = false // only the executable boot jar is built
}

tasks.bootJar {
    archiveFileName = "app.jar"
}

// Opt-in smoke tests against the real vendors (tag "live"). Each test skips itself when its API key variable is not
// set. Never part of `check`: they cost money.
val liveTest = tasks.register<Test>("liveTest") {
    description = "Calls the real vendors with minimal prompts; needs PL_*_API_KEY variables."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform {
        includeTags("live")
    }
    // Never cached and never up to date: a live test must really call the vendor every time it is asked for.
    outputs.cacheIf { false }
    outputs.upToDateWhen { false }
}

// The offline test tasks give the same result whatever the shell holds: the vendor keys of the developer's environment
// are removed from the test JVM, so no automated test can reach a real vendor. Only liveTest keeps them (it exists to
// call the vendors).
tasks.withType<Test>().configureEach {
    if (name != "liveTest") {
        listOf("PL_ANTHROPIC_API_KEY", "PL_VOYAGE_API_KEY", "PL_OPENAI_API_KEY", "PL_TYPESAFE_API_KEY",
            "ANTHROPIC_API_KEY", "OPENAI_API_KEY").forEach { environment.remove(it) }
    }
}

// Test logging, in one place for every test task: skipped and failed tests are reported with the full exception, its
// causes and the stack trace. The tasks that are run for their output (live calls, timings) also list passed tests and
// show what the tests print.
tasks.withType<Test>().configureEach {
    val verbose = name in setOf("liveTest", "timingTest")
    testLogging {
        events = if (verbose) setOf(TestLogEvent.PASSED, TestLogEvent.SKIPPED, TestLogEvent.FAILED)
        else setOf(TestLogEvent.SKIPPED, TestLogEvent.FAILED)
        showStandardStreams = verbose
        exceptionFormat = TestExceptionFormat.FULL
        showCauses = true
        showStackTraces = true
    }
}
