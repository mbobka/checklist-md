import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.intellij.platform")
}

group = "com.mbobka"
version = "1.0.2"

dependencies {
    testImplementation("junit:junit:4.13.2")

    intellijPlatform {
        // Lowest supported platform; the plugin only needs com.intellij.modules.platform.
        intellijIdea("2026.2.6")
        testFramework(TestFrameworkType.Platform)
    }
}

intellijPlatform {
    // Otherwise the build launches a headless IDE to index the settings page.
    buildSearchableOptions = false

    pluginConfiguration {
        ideaVersion {
            sinceBuild = "262"
            untilBuild = provider { null }
        }
    }

    pluginVerification {
        ides {
            current()
        }
    }

    // Updates after the first, manual upload: `./build.ps1 -Tasks publishPlugin` with PUBLISH_TOKEN from
    // JetBrains Marketplace (profile → My Tokens).
    publishing {
        token = providers.environmentVariable("PUBLISH_TOKEN")
    }
}

kotlin {
    compilerOptions {
        // Without this Kotlin emits bridges for every default method of platform interfaces, and the verifier
        // reports them as our own overrides of deprecated / experimental API.
        freeCompilerArgs.add("-jvm-default=no-compatibility")
    }
}

tasks.test {
    testLogging {
        events("failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
}
