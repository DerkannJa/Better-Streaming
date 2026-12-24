plugins { kotlin("jvm"); application }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
// org.json gehört auf Android zum System; nur Tests und Probe-Werkzeug bringen es selbst mit.
val json = "org.json:json:20240303"
dependencies {
    compileOnly(json)
    runtimeOnly(json)
    testImplementation(json)
    testImplementation(kotlin("test"))
}
application { mainClass.set("betterstreaming.core.ProbeKt") }
tasks.test { useJUnitPlatform(); testLogging { events("passed", "failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL } }
