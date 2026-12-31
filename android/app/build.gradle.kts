import java.util.Properties

plugins {
    id("opencode.android.application")
}

// The languages the app is translated into (docs/translating.md).
val appLanguages = listOf(
    "en", "am", "ar", "az", "b+pa+Arab", "bg", "bn", "bs", "ca", "cs", "da", "de", "dv", "dz", "el",
    "es", "et", "fa", "fi", "fo", "fr", "hi", "hr", "hu", "hy", "in", "is", "it", "iw", "ja", "ka",
    "km", "ko", "lo", "lt", "lv", "mk", "mn", "ms", "my", "nb", "ne", "nl", "pl", "pt-rBR", "ro",
    "ru", "si", "sk", "sl", "sq", "sr", "sv", "tg", "th", "tk", "tr", "uk", "ur", "uz", "vi",
    "zh-rCN", "zh-rTW",
)

// Fork version: android/VERSION is "X.Y.Z.N" — X.Y.Z is the official android/vX.Y.Z tag the
// branch sits on, N this fork's release count for it (scripts/publish-release.py bumps it).
// OC_VERSION_* environment variables still win when set.
val forkVersion = providers.fileContents(rootProject.layout.projectDirectory.file("VERSION")).asText.orNull?.trim().orEmpty()

fun forkVersionCode(version: String): Int {
    val parts = version.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val major = parts.getOrElse(0) { 0 }
    val minor = parts.getOrElse(1) { 0 }
    val patch = parts.getOrElse(2) { 0 }
    val fork = parts.getOrElse(3) { 0 }
    require(minor in 0..99 && patch in 0..99 && fork in 0..99) { "VERSION $version: minor, patch and fork must be 0..99" }
    return major * 1_000_000 + minor * 10_000 + patch * 100 + fork
}

val opencodeConfigDir = File(System.getProperty("user.home"), ".config/opencode")
val releaseKeystoreProperties = Properties().apply {
    val f = File(opencodeConfigDir, "android-release-keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val hasReleaseSigning = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
    .all { !releaseKeystoreProperties.getProperty(it).isNullOrBlank() }

android {
    namespace = "ai.opencode.app"
    defaultConfig {
        applicationId = "com.vfb.opencode"
        // CI's OC_VERSION_* stamps win; otherwise VERSION sets the name and code.
        versionCode = providers.environmentVariable("OC_VERSION_CODE").orNull?.toIntOrNull()
            ?: forkVersionCode(forkVersion.ifEmpty { "0.1.0.0" })
        versionName = providers.environmentVariable("OC_VERSION_NAME").orNull
            ?: ((forkVersion.ifEmpty { "0.1.0" }) + (providers.environmentVariable("OC_VERSION_SUFFIX").orNull?.let { "-$it" } ?: ""))
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                val storeFileValue = releaseKeystoreProperties.getProperty("storeFile")
                val storeFileCandidate = File(storeFileValue)
                storeFile = if (storeFileCandidate.isAbsolute) storeFileCandidate else File(opencodeConfigDir, storeFileValue)
                storePassword = releaseKeystoreProperties.getProperty("storePassword")
                keyAlias = releaseKeystoreProperties.getProperty("keyAlias")
                keyPassword = releaseKeystoreProperties.getProperty("keyPassword")
            }
        }
    }
    // Sideload releases stay debuggable and unminified and are signed with the shared release key.
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
            isDebuggable = true
            isMinifyEnabled = false
            isShrinkResources = false
        }
        create("benchmark") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            applicationIdSuffix = ".benchmark"
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            isProfileable = true
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures {
        buildConfig = true
    }
    androidResources {
        // Library (Material, AndroidX) translations are kept only for the app's own languages, so
        // their labels, e.g. a sheet's "Drag handle", never read in a language the app isn't in.
        localeFilters += appLanguages
        // Android's per-app language setting lists the languages that have a values-xx folder.
        generateLocaleConfig = true
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":server"))
    implementation(project(":feature:session"))
    implementation(project(":feature:transcript"))
    implementation(project(":feature:composer"))
    implementation(project(":feature:drawer"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:voice"))
    implementation(project(":feature:media"))
    implementation(project(":feature:system"))
    implementation(project(":devtools"))
    implementation(libs.compose.material3)
    implementation(libs.compose.material3.adaptive)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.work.runtime)
    debugImplementation(libs.compose.ui.tooling)
    // TestIsolationGuard, WireFixture and the network block (see AGENTS.md "Tests").
    testImplementation(testFixtures(project(":server")))
    // AppWideWorkTests: real window stores, whose sends need Android's main looper.
    testImplementation(libs.robolectric)
    constraints {
        implementation(libs.androidx.fragment) {
            because("Firebase Messaging's Play services pull in fragment 1.1.0, which Google Play flags as outdated")
        }
        implementation(libs.androidx.navigationevent) {
            because("1.1.x throws when a popup closes during a predictive back gesture")
        }
    }
}
