plugins {
    // Kotlin support is built into the Android plugin since version 9.
    id("com.android.application") version "9.5.3" apply false
}

// Kotlin style, set up in .editorconfig. "gradlew ktlint" checks it, "gradlew ktlintFormat" fixes most of it.
val ktlint: Configuration by configurations.creating
dependencies {
    ktlint("com.pinterest.ktlint:ktlint-cli:1.8.0") {
        attributes { attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL)) }
    }
}
for ((task, options) in mapOf("ktlint" to emptyList(), "ktlintFormat" to listOf("--format"))) {
    tasks.register<JavaExec>(task) {
        group = "verification"
        description = if (options.isEmpty()) "Checks the style of all Kotlin files." else "Fixes the style of all Kotlin files."
        classpath = ktlint
        mainClass = "com.pinterest.ktlint.Main"
        workingDir = rootDir.parentFile
        jvmArgs("--add-opens=java.base/java.lang=ALL-UNNAMED")
        args(options + listOf("--relative", "android/**/*.kt", "android/**/*.kts", "tests/**/*.kt", "tests/**/*.kts", "!**/build/**"))
    }
}
