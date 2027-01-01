import java.util.Properties

/** Every release's notes (`release-notes/<versionName>.json`) as one asset, `changelog.json`: Settings → What's new. */
abstract class ChangelogAsset : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val notes: DirectoryProperty

    @get:OutputDirectory
    abstract val out: DirectoryProperty

    @TaskAction
    fun write() {
        val files = notes.get().asFile.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
        val body = files.joinToString(",\n") { f -> "\"" + f.name.removeSuffix(".json") + "\": " + f.readText(Charsets.UTF_8).trim() }
        val dir = out.get().asFile
        dir.mkdirs()
        File(dir, "changelog.json").writeText("{\n$body\n}\n", Charsets.UTF_8)
    }
}

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release signing: env (CI) or ~/.hdyn-signing/keystore.properties (this PC). Never in the repo.
val signingProps = Properties().apply {
    val f = File(System.getProperty("user.home"), ".hdyn-signing/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(env: String, prop: String): String? =
    System.getenv(env)?.takeIf { it.isNotBlank() } ?: signingProps.getProperty(prop)

fun git(vararg args: String): String = runCatching {
    providers.exec { commandLine("git", *args); isIgnoreExitValue = true }.standardOutput.asText.get().trim()
}.getOrDefault("")

android {
    namespace = "es.makensi.hdyn"
    compileSdk = 35

    defaultConfig {
        applicationId = "es.makensi.hdyn"
        minSdk = 29
        targetSdk = 35
        versionCode = 19
        versionName = "0.1.18-alpha"
        resourceConfigurations += listOf("en", "es")
        val sha = git("rev-parse", "--short=10", "HEAD").ifEmpty { "unknown" }
        val dirty = if (git("status", "--porcelain").isNotEmpty()) "+dirty" else ""
        buildConfigField("String", "GIT_SHA", "\"$sha$dirty\"")
        buildConfigField("String", "GIT_DATE", "\"${git("show", "-s", "--format=%cs", "HEAD").ifEmpty { "-" }}\"")
    }

    signingConfigs {
        create("release") {
            signingValue("RELEASE_STORE_FILE", "storeFile")?.let { storeFile = file(it) }
            storePassword = signingValue("RELEASE_STORE_PASSWORD", "storePassword")
            keyAlias = signingValue("RELEASE_KEY_ALIAS", "keyAlias")
            keyPassword = signingValue("RELEASE_KEY_PASSWORD", "keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            applicationIdSuffix = ".debug" // coexists with the release; never self-updates
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging { dex { useLegacyPackaging = true } }

    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.process)
    implementation(libs.lifecycle.service)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.work.runtime)
    implementation(libs.play.services.location)
    implementation(libs.osmdroid.android)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.okhttp.mockwebserver)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach { useJUnitPlatform() }

val changelogAsset = tasks.register<ChangelogAsset>("changelogAsset") {
    notes.set(rootProject.layout.projectDirectory.dir("release-notes"))
}
androidComponents {
    onVariants { v -> v.sources.assets?.addGeneratedSourceDirectory(changelogAsset, ChangelogAsset::out) }
}
