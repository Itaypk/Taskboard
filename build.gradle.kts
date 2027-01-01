import org.gradle.language.jvm.tasks.ProcessResources

plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.spring") version "2.5.0"
    id("org.springframework.boot") version "4.2.1"
    id("io.spring.dependency-management") version "1.1.7"
    kotlin("plugin.jpa") version "2.5.0"
    kotlin("plugin.lombok") version "2.5.0"
}

group = "dev.itayp"
version = "0.0.1-SNAPSHOT"

// Full git commit, baked into build-info.properties so the running app can report which build it is
// (the sync endpoint surfaces it and the SPA prompts a refresh when it changes; /api/version serves it
// to the deploy's commit check). Best-effort: falls back
// to "unknown" when git isn't available (e.g. a source-only build environment).
val gitCommit: String = runCatching {
    val process = ProcessBuilder("git", "rev-parse", "HEAD")
        .directory(rootDir)
        .redirectErrorStream(true)
        .start()
    val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
    if (process.waitFor() == 0 && output.isNotEmpty()) output else "unknown"
}.getOrDefault("unknown")

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
    // Nescioquid — our own extracted libraries (envelope-crypto, openrouter-client), built on demand.
    // JitPack will serve any GitHub repo as a package, so it may supply only this group, and only it
    // may. Checksums are pinned in gradle/verification-metadata.xml.
    exclusiveContent {
        forRepository { maven { url = uri("https://jitpack.io") } }
        filter { includeGroup("com.github.Itaypk.Nescioquid") }
    }
}

dependencies {
    implementation("org.springframework.boot:spring-boot-h2console")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    // Extracted libraries (JitPack). Multi-module repo github.com/Itaypk/Nescioquid; JVM 25.
    // A version bump needs new checksums, or the build fails: run
    // `./gradlew --write-verification-metadata sha256 dependencies`, then delete the old version's entries.
    implementation("com.github.Itaypk.Nescioquid:envelope-crypto:0.16.0")
    implementation("com.github.Itaypk.Nescioquid:openrouter-client:0.18.0")
    implementation("com.github.Itaypk.Nescioquid:telegram-oidc-login:0.16.0")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.security:spring-security-oauth2-authorization-server")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.session:spring-session-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-liquibase")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-mail")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("tools.jackson.module:jackson-module-kotlin")
    implementation("org.liquibase:liquibase-core")
    implementation("io.micrometer:micrometer-registry-prometheus:1.18.1")
    implementation("net.logstash.logback:logstash-logback-encoder:9.0")
    implementation("com.github.jknack:handlebars:4.6.1")
    implementation("org.commonmark:commonmark:0.33.0")
    implementation("org.jsoup:jsoup:1.24.1")
    // Remote MCP server (#257): the plain SDK, not Spring AI. Two artifacts: the protocol core and
    // its Jackson 3 binding, which the SDK finds through ServiceLoader.
    implementation("io.modelcontextprotocol.sdk:mcp-core:2.2.1")
    implementation("io.modelcontextprotocol.sdk:mcp-json-jackson3:2.2.1")
    // Reading other calendars over ICS (GitHub issues #347, #413): parsing with recurrence expansion,
    // and an HTTP client whose DNS hook can refuse private addresses (SSRF guard). OkHttp is already
    // here through the Telegram client; Apache HttpClient would do too, but Spring would then pick
    // it over the JDK client for every RestTemplate/RestClient in the app.
    implementation("org.mnode.ical4j:ical4j:4.5.2")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.telegram:telegrambots-springboot-longpolling-starter:10.4.0")
    implementation("org.telegram:telegrambots-client:10.4.0")
    runtimeOnly("com.h2database:h2")
    runtimeOnly("org.postgresql:postgresql")
    // Required for the Telegram library
    compileOnly("org.projectlombok:lombok:1.18.48")
    //annotationProcessor("org.projectlombok:lombok:1.18.46")
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-restclient")
    testImplementation("org.springframework.boot:spring-boot-resttestclient")
    testImplementation("org.mockito.kotlin:mockito-kotlin:6.4.0")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.testcontainers:testcontainers-postgresql:2.0.5")
    testImplementation("org.testcontainers:testcontainers:2.0.5")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter:2.0.5")
    testImplementation(kotlin("test"))
}

dependencyManagement {
    imports {}
}

springBoot {
    // Generates META-INF/build-info.properties; AppVersion reads the commit. The FULL sha, not
    // --short: the ops repo's deploy compares it against the release's commit for equality.
    buildInfo {
        properties {
            additional.put("commit", gitCommit)
        }
    }
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll("-Xjsr305=strict", "-opt-in=kotlin.uuid.ExperimentalUuidApi")
    }
}

allOpen {
    annotation("jakarta.persistence.Entity")
    annotation("jakarta.persistence.MappedSuperclass")
    annotation("jakarta.persistence.Embeddable")
}

tasks.withType<Test> {
    useJUnitPlatform()

    // Spring caches every distinct test context until the JVM exits, and together they outgrow
    // Gradle's default of 512 MB.
    maxHeapSize = "1g"

    // Speed up Spring context startup in tests; safe because tests only exercise the slice they need.
    systemProperty("spring.main.lazy-initialization", "true")

    testLogging {
        events("started", "passed", "failed", "standard_out", "standard_error")
    }
}

tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    // Disables the C2 JIT compiler for faster startup (though worse performance)
    jvmArgs("-XX:TieredStopAtLevel=1")
    args("--spring.profiles.active=dev")
}

val frontendDir = layout.projectDirectory.dir("tasker-frontend")
val frontendDist = frontendDir.dir("dist")
val isWindows = System.getProperty("os.name").lowercase().contains("windows")
val npmCmd = if (isWindows) "npm.cmd" else "npm"

val npmInstall = tasks.register<Exec>("npmInstall") {
    description = "Runs the NPM install step"
    workingDir = frontendDir.asFile
    commandLine(npmCmd, "ci")
    inputs.file(frontendDir.file("package.json"))
    inputs.file(frontendDir.file("package-lock.json"))
    outputs.file(frontendDir.file("node_modules/.package-lock.json"))
}

val buildFrontend = tasks.register<Exec>("buildFrontend") {
    description = "Builds the frontend"
    dependsOn(npmInstall)
    workingDir = frontendDir.asFile
    commandLine(npmCmd, "run", "build")
    inputs.dir(frontendDir.dir("src"))
    inputs.dir(frontendDir.dir("public"))
    inputs.file(frontendDir.file("index.html"))
    inputs.file(frontendDir.file("vite.config.ts"))
    inputs.file(frontendDir.file("tsconfig.json"))
    inputs.file(frontendDir.file("tsconfig.app.json"))
    inputs.file(frontendDir.file("tsconfig.node.json"))
    inputs.file(frontendDir.file("package.json"))
    inputs.file(frontendDir.file("package-lock.json"))
    outputs.dir(frontendDist)
}

tasks.named<ProcessResources>("processResources") {
    // The bundle is part of the app, not an optional extra: IndexHtmlController renders every page
    // from static/index.html, so a classpath without it answers each one with a 404 (and fails
    // IndexHtmlIntegrationTest). buildFrontend is incremental, so this costs nothing once it's built.
    // For a backend-only loop without Node, `-x buildFrontend` reuses whatever dist/ is there.
    dependsOn(buildFrontend)
    from(frontendDist) { into("static") }
    // The static content pages' markdown, which IndexHtmlController renders into the document for
    // clients that don't run JavaScript. Copied straight from the sources (not from dist/), so it is
    // on the classpath without an npm build.
    from(frontendDir.dir("src/auth")) {
        include("*.md")
        into("content")
    }
}

// Kept as the name CI and the self-hosting guide use; `build` bundles the frontend itself now.
tasks.register("release") {
    group = "build"
    description = "Builds the full application with the frontend bundle embedded in the JAR"
    dependsOn("build")
}
