import java.util.Properties

plugins {
    id("com.android.application")
}

val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

/** storeFile -> SIGNING_STORE_FILE, keyAlias -> SIGNING_KEY_ALIAS, and so on. */
fun signing(name: String): String? =
    keystoreProperties.getProperty(name)
        ?: System.getenv("SIGNING_" + name.replace(Regex("([A-Z])"), "_$1").uppercase())?.takeIf { it.isNotEmpty() }

/** The release workflow passes the version from the tag: -PappVersion=1.2.3 */
val appVersion = providers.gradleProperty("appVersion").getOrElse("0.0.1")

android {
    namespace = "com.metergames.pastebounce"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.metergames.pastebounce"
        minSdk = 29
        targetSdk = 36
        versionName = appVersion
        versionCode = appVersion.split(".").map { it.toInt() }.let { (major, minor, patch) -> major * 10000 + minor * 100 + patch }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { aidl = true }

    // Release signing comes from android/keystore.properties (git-ignored) or, in CI, from environment variables.
    // Without either, release builds are simply left unsigned.
    signingConfigs {
        if (signing("storeFile") != null) create("release") {
            storeFile = rootProject.file(signing("storeFile")!!)
            storePassword = signing("storePassword")
            keyAlias = signing("keyAlias")
            keyPassword = signing("keyPassword")
        }
    }
    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.findByName("release")
            // Leaves out the parts of Kotlin that aren't used.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    lint {
        warningsAsErrors = true
        // targetSdk is what Google Play requires. Raising it is a decision, not a chore: 37 needs a new permission.
        // Newer versions of the build tools are Dependabot's job, so they shouldn't fail someone's pull request.
        disable += setOf("OldTargetApi", "GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable", "PluralsCandidate")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Only for tests. The app itself uses nothing but Android and Kotlin.
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
