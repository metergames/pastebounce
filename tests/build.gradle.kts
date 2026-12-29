// The transfer test: the phone's real network code against the real PC app, both directions.
// See ProtocolHarness.kt for how to run it.
plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

kotlin {
    jvmToolchain(17)
    sourceSets["main"].kotlin.apply {
        setSrcDirs(listOf(projectDir, rootDir.resolve("app/src/main/java")))
        // The test itself, and the part of the phone app that doesn't need Android.
        setIncludes(listOf("ProtocolHarness.kt", "com/metergames/pastebounce/PcClient.kt"))
    }
}

application {
    mainClass = "ProtocolHarnessKt"
    applicationDefaultJvmArgs = listOf("-Dfile.encoding=UTF-8")
}

tasks.named<JavaExec>("run") {
    if (args.isNullOrEmpty()) args(rootDir.resolve("../windows/bin/Release/net48/PasteBounce.exe").canonicalPath)
}
