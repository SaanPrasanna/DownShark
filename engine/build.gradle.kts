plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
val natives: Configuration by configurations.creating

val windows = System.getProperty("os.name").startsWith("Windows")

dependencies {
    api("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    implementation("org.libtorrent4j:libtorrent4j:2.1.0-39")
    natives("org.libtorrent4j:libtorrent4j-${if (windows) "windows" else "linux"}:2.1.0-39")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    testImplementation("junit:junit:4.13.2")
}
val unpackNatives by tasks.registering(Copy::class) {
    from({ natives.map { zipTree(it) } }) { include("**/*.dll", "**/x86_64/*.so"); eachFile { path = name } }
    includeEmptyDirs = false
    into(layout.buildDirectory.dir("natives"))
}

tasks.test {
    dependsOn(unpackNatives)
    systemProperty("libtorrent4j.jni.path", layout.buildDirectory.file(if (windows) "natives/libtorrent4j.dll" else "natives/libtorrent4j.so").get().asFile.path)
    maxParallelForks = 4
    if (project.hasProperty("live")) { systemProperty("live", "true"); systemProperty("urls", project.property("live").toString()) }
    testLogging { events("passed", "failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.SHORT }
}
