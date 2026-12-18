plugins {
    java
    application
    id("org.javamodularity.moduleplugin") version "1.8.15"
    id("org.openjfx.javafxplugin") version "0.0.13"
    id("org.beryx.jlink") version "2.25.0"
    id("io.freefair.lombok") version "8.11"
}

group = "com.juanpablo.evermail"
version = "1.0.4"

repositories {
    mavenCentral()
}

val junitVersion = "5.12.1"
val jsoupCoordinates = "org.jsoup:jsoup:1.22.2"
val javadocTools by configurations.creating { isCanBeConsumed = false }

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.release.set(21)
}

application {
    mainModule.set("com.juanpablo.evermail")
    mainClass.set("com.juanpablo.evermail.App")
}

javafx {
    version = "21.0.13"
    modules = listOf("javafx.controls", "javafx.fxml", "javafx.web")
}

dependencies {
    implementation("net.java.dev.jna:jna:5.13.0")
    implementation("net.java.dev.jna:jna-platform:5.13.0")
    implementation(jsoupCoordinates)
    javadocTools(jsoupCoordinates)
    implementation("com.helger:ph-css:7.0.4")
    implementation("org.slf4j:slf4j-api:2.0.9")
    // Explicitly preserve the current no-logging behavior for third-party libraries.
    runtimeOnly("org.slf4j:slf4j-nop:2.0.9")
    // Jakarta Mail - IMAP/SMTP protocols
    implementation("org.eclipse.angus:jakarta.mail:2.0.3")

    // SQLite - local caching
    implementation("org.xerial:sqlite-jdbc:3.54.1.0")

    // dotenv-java - .env loading for OAuth Client Secrets
    implementation("io.github.cdimascio:dotenv-java:3.0.2")

    implementation("com.google.code.gson:gson:2.11.0")

    // java-keyring - OS credential store (Windows Credential Manager / macOS Keychain / Linux Secret Service)
    implementation("com.github.javakeyring:java-keyring:1.0.4")

    testImplementation("org.junit.jupiter:junit-jupiter-api:${junitVersion}")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:${junitVersion}")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.12.1")
}

// Expand annotations on the classpath. Javadoc receives the original JPMS descriptor below.
val javadocSources by tasks.registering(Sync::class) {
    from(sourceSets.main.get().java)
    exclude("module-info.java")
    into(layout.buildDirectory.dir("tmp/javadocSources"))
}

afterEvaluate {
    // FreeFair sets Delombok's source directories after evaluating the project.
    tasks.named<io.freefair.gradle.plugins.lombok.tasks.Delombok>("delombok") {
        dependsOn(javadocSources)
        input.setFrom(layout.buildDirectory.dir("tmp/javadocSources"))
    }
}

tasks.javadoc {
    source("src/main/java/module-info.java")
    title = "Evermail ${project.version} — Java API"
    val toolsDir = layout.projectDirectory.dir("tools/javadoc")
    val figures = layout.projectDirectory.dir("docs/javadoc/figures")
    val fonts = fileTree("src/main/resources/com/juanpablo/evermail/fonts") {
        include("Inter-400.ttf", "Inter-600.ttf", "InriaSerif-400.ttf", "inter-OFL.txt", "inriaserif-OFL.txt")
    }
    val launcher = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
    inputs.dir(toolsDir)
    inputs.dir(figures)
    inputs.files(fonts).withPropertyName("referenceFonts").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(javadocTools).withPropertyName("javadocTools").withNormalizer(ClasspathNormalizer::class)
    (options as StandardJavadocDocletOptions).apply {
        locale = "en"
        encoding = "UTF-8"
        charSet = "UTF-8"
        memberLevel = JavadocMemberLevel.PACKAGE
        addBooleanOption("Xdoclint:all,-missing", true)
    }
    // Build both offline editions from a single doclet run and the same search index.
    doLast {
        val referenceSite = providers.javaexec {
            executable = launcher.get().executablePath.asFile.absolutePath
            classpath = javadocTools
            mainClass.set(toolsDir.file("ReferenceSite.java").asFile.absolutePath)
            args(destinationDir!!.absolutePath, toolsDir.asFile, figures.asFile, project.version.toString())
            isIgnoreExitValue = true
        }
        if (referenceSite.result.get().exitValue != 0) {
            throw GradleException("ReferenceSite: " + referenceSite.standardError.asText.get())
        }
        copy {
            from(fonts)
            into(destinationDir!!.resolve("evermail-assets/fonts"))
        }
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
}

// Exercise the real module path too: unit tests can mask unresolved runtime modules.
tasks.register<JavaExec>("verifyMailRuntime") {
    group = "verification"
    description = "Checks HTML/CSS parsing on the application module path without accounts or network."
    dependsOn(tasks.testClasses)
    // Include filename-derived automatic modules such as java.keyring as well.
    classpath = files()
    mainModule.set("com.juanpablo.evermail")
    mainClass.set("com.juanpablo.evermail.util.MailRuntimeProbe")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    doFirst {
        jvmArgs("--module-path", sourceSets.main.get().runtimeClasspath.asPath,
                "--patch-module", "com.juanpablo.evermail=${files(sourceSets.test.get().output.classesDirs, sourceSets.main.get().output.resourcesDir).asPath}")
    }
}

tasks.check { dependsOn("verifyMailRuntime") }

tasks.register<JavaExec>("measureUiMemory") {
    group = "verification"
    description = "Measures heap and Windows process memory with a simulated session and synthetic mail."
    dependsOn(tasks.testClasses)
    classpath = files()
    mainModule.set("com.juanpablo.evermail")
    mainClass.set("com.juanpablo.evermail.ui.UiMemoryProbe")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    minHeapSize = "32m"
    maxHeapSize = "512m"
    doFirst {
        jvmArgs("--module-path", sourceSets.main.get().runtimeClasspath.asPath,
                "--patch-module", "com.juanpablo.evermail=${files(sourceSets.test.get().output.classesDirs, sourceSets.main.get().output.resourcesDir).asPath}")
    }
}

tasks.register<JavaExec>("diagnoseMail") {
    group = "verification"
    description = "Checks saved mail sessions without sending messages or exposing credentials."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.juanpablo.evermail.diagnostics.MailDiagnostics")
    modularity.inferModulePath.set(false)
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}

tasks.register<JavaExec>("measureMailReads") {
    group = "verification"
    description = "Measures first and cached reads of up to three messages without logging private data."
    dependsOn(tasks.classes)
    classpath = files()
    mainModule.set("com.juanpablo.evermail")
    mainClass.set("com.juanpablo.evermail.diagnostics.ReadTimings")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    doFirst { jvmArgs("--module-path", sourceSets.main.get().runtimeClasspath.asPath) }
}

tasks.register<JavaExec>("diagnoseAvatars") {
    group = "verification"
    description = "Checks People API and one thumbnail without changing local data or logging identities."
    dependsOn(tasks.classes)
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.juanpablo.evermail.diagnostics.AvatarDiagnostics")
    modularity.inferModulePath.set(false)
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}

jlink {
    imageZip.set(layout.buildDirectory.file("/distributions/app-${javafx.platform.classifier}.zip"))
    options.set(listOf("--strip-debug", "--compress", "2", "--no-header-files", "--no-man-pages"))
    launcher {
        name = "app"
    }
}
