enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
    // AGP 9.5.3 bundles R8 9.5.29, which miscompiles Compose code: pausing from
    // the open player crashed release builds (#115). Remove this block once AGP
    // ships R8 9.5.39 or newer.
    buildscript {
        repositories { google() }
        dependencies { classpath("com.android.tools:r8:9.5.39") }
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        mavenLocal()
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "Kreate"
include(":composeApp")
// Projects from extensions
include(":oldtube")
project(":oldtube").projectDir = file("extensions/innertube")
include(":kugou")
project(":kugou").projectDir = file("extensions/kugou")
include(":lrclib")
project(":lrclib").projectDir = file("extensions/lrclib")
include(":discord")
project(":discord").projectDir = file("extensions/discord")
// Submodules
include(":innertube")
project(":innertube").projectDir = file("modules/innertube")
include(":innertubex")
project(":innertubex").projectDir = file("modules/innertubex")
include(":kizzy")
project(":kizzy").projectDir = file("modules/kizzy/gateway")
include(":kizzyDomain")
project(":kizzyDomain").projectDir = file("modules/kizzy/domain")
