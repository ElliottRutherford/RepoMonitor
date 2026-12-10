plugins {
    application
    id("org.openjfx.javafxplugin") version "0.1.0"
}

repositories {
    mavenCentral()
}

// Sources stay in src/repomonitor and tests in test/repomonitor (not Gradle's src/main/java layout).
sourceSets {
    main { java.setSrcDirs(listOf("src")) }
    test { java.setSrcDirs(listOf("test")) }
}

dependencies {
    implementation("com.anthropic:anthropic-java:3.17.0")   // Claude API, for the AI verdict on stale repos
    implementation("com.github.stephenc.jcip:jcip-annotations:1.0-1")   // TEST ONLY: throwaway PR for the @v1 action

    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

javafx {
    version = "21.0.13"
    modules = listOf("javafx.controls")
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 21
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-serial", "-Xlint:-processing"))
}

application {
    mainClass = "repomonitor.App"   // ./gradlew run starts the desktop app
}

tasks.test {
    useJUnitPlatform()
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

// ./gradlew packageApp   builds build/app/Repo Health Monitor/, a folder with "Repo Health Monitor.exe"
// (or the macOS/Linux equivalent) and its own Java, so it starts without Gradle or a JDK.
// ./gradlew packageZip   zips that folder to share it.
val appName = "Repo Health Monitor"
val jpackageInput = layout.buildDirectory.dir("jpackage/input")
val jpackageFx = layout.buildDirectory.dir("jpackage/javafx")
val appDir = layout.buildDirectory.dir("app")

tasks.register<Sync>("prepareJpackage") {
    description = "Collects the jars for jpackage, except JavaFX."
    from(tasks.jar)
    from(configurations.runtimeClasspath) { exclude("javafx-*") }
    into(jpackageInput)
}

tasks.register<Sync>("prepareJavafx") {
    description = "Collects the JavaFX jars, which jpackage builds into the bundled Java runtime."
    from(configurations.runtimeClasspath) { include("javafx-*") }
    into(jpackageFx)
}

tasks.register<Exec>("packageApp") {
    group = "distribution"
    description = "Builds a self-contained app folder with jpackage (no JDK needed to run it)."
    dependsOn("prepareJpackage", "prepareJavafx")
    inputs.dir(jpackageInput)
    inputs.dir(jpackageFx)
    outputs.dir(appDir)
    val launcher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    doFirst {
        delete(appDir)   // jpackage refuses to write into an existing folder
        val jdkBin = launcher.get().metadata.installationPath.dir("bin").asFile
        executable = jdkBin.resolve(if (org.gradle.internal.os.OperatingSystem.current().isWindows) "jpackage.exe" else "jpackage").path
    }
    args(
        "--type", "app-image",
        "--name", appName,
        "--app-version", "1.0.0",
        "--vendor", "Repo Health Monitor",
        "--input", jpackageInput.get().asFile.path,
        "--main-jar", tasks.jar.get().archiveFileName.get(),
        "--main-class", "repomonitor.App",
        "--module-path", jpackageFx.get().asFile.path,
        // Found with jdeps; jdk.crypto.ec and jdk.unsupported are needed at run time by TLS and OkHttp/Kotlin.
        "--add-modules", "java.base,java.desktop,java.logging,java.management,java.naming,java.net.http," +
                "java.prefs,java.sql,jdk.crypto.ec,jdk.unsupported,javafx.controls",
        "--jlink-options", "--strip-debug --no-header-files --no-man-pages",
        "--dest", appDir.get().asFile.path,
    )
}

tasks.register<Zip>("packageZip") {
    group = "distribution"
    description = "Zips the self-contained app folder."
    dependsOn("packageApp")
    from(appDir)
    archiveFileName = "repo-health-monitor-app.zip"
    destinationDirectory = layout.buildDirectory.dir("distributions")
}

// ./gradlew check-repos --args="my-org/* --months 6"   runs the command-line version
tasks.register<JavaExec>("check-repos") {
    group = "application"
    description = "Runs the command-line health check (see --help)."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass = "repomonitor.Main"
    workingDir = projectDir
}
