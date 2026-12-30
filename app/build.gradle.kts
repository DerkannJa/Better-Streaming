plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("plugin.compose")
}
android {
    lint { checkReleaseBuilds = false } // läuft schon als eigene Prüfung
    namespace = "betterstreaming.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "de.derkannja.betterstreaming"
        minSdk = 29
        targetSdk = 36
        // Veröffentlichte Versionen zählt GitHub hoch; ohne Nummer ist es ein lokaler Bau.
        val build = providers.gradleProperty("buildNumber").orNull?.toInt() ?: 1
        versionCode = build
        versionName = "0.3.$build"
    }
    val keyFile = System.getenv("SIGNING_FILE")
    signingConfigs {
        if (keyFile != null) create("release") {
            storeFile = file(keyFile)
            storeType = "pkcs12"
            storePassword = System.getenv("SIGNING_PASSWORD")
            keyAlias = "app"
            keyPassword = System.getenv("SIGNING_PASSWORD")
        }
    }
    buildTypes {
        release { signingConfig = signingConfigs.findByName("release") }
        // Testversion mit Wegwerf-Schlüssel: eigene ID, damit sie die spätere App nicht blockiert.
        debug { applicationIdSuffix = ".test"; versionNameSuffix = "-test" }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true; buildConfig = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
// Der Helfer für schnelle Tasten läuft auf dem Fire TV und liegt fertig übersetzt in der App.
abstract class TvHelper @Inject constructor(private val run: ExecOperations) : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val source: DirectoryProperty
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE) abstract val android: ListProperty<RegularFile>
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE) abstract val d8: ConfigurableFileCollection
    @get:OutputDirectory abstract val out: DirectoryProperty

    @TaskAction fun build() {
        val classes = temporaryDir.resolve("classes").apply { deleteRecursively(); mkdirs() }
        val files = source.get().asFile.walk().filter { it.extension == "java" }.map { it.path }.toList()
        val cp = android.get().joinToString(File.pathSeparator) { it.asFile.path }
        val code = javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, "-encoding", "UTF-8", "-nowarn", "-Xlint:-options", "-source", "8", "-target", "8", "-cp", cp, "-d", classes.path, *files.toTypedArray())
        check(code == 0) { "Helfer für den Fire TV lässt sich nicht übersetzen" }
        run.javaexec {
            classpath(d8); mainClass.set("com.android.tools.r8.D8")
            args(listOf("--release", "--min-api", "25") + android.get().flatMap { listOf("--lib", it.asFile.path) } + listOf("--output", out.get().file("tvkeys.jar").asFile.path) + classes.walk().filter { it.extension == "class" }.map { it.path })
        }
    }
}
val tvHelper = tasks.register<TvHelper>("tvHelper") {
    source.set(layout.projectDirectory.dir("src/tv"))
    android.set(androidComponents.sdkComponents.bootClasspath)
    val tools = project.extensions.getByType<com.android.build.api.dsl.ApplicationExtension>().buildToolsVersion
    d8.from(androidComponents.sdkComponents.sdkDirectory.map { it.file("build-tools/$tools/lib/d8.jar") })
}
androidComponents.onVariants { it.sources.assets?.addGeneratedSourceDirectory(tvHelper, TvHelper::out) }
dependencies {
    implementation(project(":core")) { exclude(group = "org.json") }
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("dev.mobile:dadb:2.0.0")
    implementation("io.coil-kt.coil3:coil-compose:3.3.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.3.0")
    implementation("androidx.work:work-runtime:2.11.0")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
