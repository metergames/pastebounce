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

android {
    namespace = "com.metergames.pastebounce"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.metergames.pastebounce"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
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
        getByName("release") { signingConfig = signingConfigs.findByName("release") }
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
