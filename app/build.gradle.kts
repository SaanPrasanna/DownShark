plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "downshark.app"
    compileSdk = 36
    defaultConfig { applicationId = "downshark.app"; minSdk = 29; targetSdk = 34; versionCode = 10; versionName = "1.7.0" }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    splits { abi { isEnable = true; reset(); include("arm64-v8a", "x86_64"); isUniversalApk = true } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}
dependencies {
    implementation("org.libtorrent4j:libtorrent4j-android-arm64:2.1.0-39")
    implementation("org.libtorrent4j:libtorrent4j-android-x86_64:2.1.0-39")
    implementation(project(":engine"))
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.webkit:webkit:1.13.0")
    implementation("androidx.media3:media3-exoplayer:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}

val checkChangelog by tasks.registering {
    val log = rootProject.file("CHANGELOG.md")
    val version = android.defaultConfig.versionName!!
    inputs.file(log)
    inputs.property("version", version)
    doLast { check(Regex("(?m)^## \\[${Regex.escape(version)}] - \\d{4}-\\d\\d-\\d\\d").containsMatchIn(log.readText())) { "CHANGELOG.md has no dated entry for $version" } }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(checkChangelog) }

abstract class CopyChangelog : DefaultTask() {
    @get:InputFile abstract val log: RegularFileProperty
    @get:InputFile abstract val licence: RegularFileProperty
    @get:OutputDirectory abstract val out: DirectoryProperty
    @TaskAction fun copy() {
        log.get().asFile.copyTo(out.get().file("CHANGELOG.md").asFile, overwrite = true)
        licence.get().asFile.copyTo(out.get().file("LICENSE.txt").asFile, overwrite = true)
    }
}
val copyChangelog by tasks.registering(CopyChangelog::class) {
    log = rootProject.layout.projectDirectory.file("CHANGELOG.md")
    licence = rootProject.layout.projectDirectory.file("LICENSE")
}
androidComponents { onVariants { it.sources.assets?.addGeneratedSourceDirectory(copyChangelog, CopyChangelog::out) } }
