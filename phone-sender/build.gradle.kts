import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    jacoco
}

jacoco {
    toolVersion = "0.8.12"
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use(::load)
    }
}
val releaseStorePath = (System.getenv("WAVEBRIDGE_KEYSTORE_PATH") ?: keystoreProps.getProperty("storeFile"))?.takeIf { it.isNotBlank() }
val releaseStorePass = (System.getenv("WAVEBRIDGE_KEYSTORE_PASSWORD") ?: keystoreProps.getProperty("storePassword"))?.takeIf { it.isNotBlank() }
val releaseKeyAlias = (System.getenv("WAVEBRIDGE_KEY_ALIAS") ?: keystoreProps.getProperty("keyAlias"))?.takeIf { it.isNotBlank() }
val releaseKeyPass = (System.getenv("WAVEBRIDGE_KEY_PASSWORD") ?: keystoreProps.getProperty("keyPassword"))?.takeIf { it.isNotBlank() }
val hasReleaseSigning = releaseStorePath != null &&
    rootProject.file(releaseStorePath).exists() &&
    releaseStorePass != null &&
    releaseKeyAlias != null &&
    releaseKeyPass != null

android {
    namespace = "com.ilya.tvstream.sender"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.ilya.tvstream.sender"
        minSdk = 29
        targetSdk = 35
        versionCode = 3
        versionName = "1.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    androidResources {
        generateLocaleConfig = true
        localeFilters += listOf(
            "en", "ru", "es", "zh-rCN", "de", "ja", "fr", "ko", "zh-rTW", "it", "pt", "pt-rBR", "pl"
        )
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    signingConfigs {
        if (hasReleaseSigning && releaseStorePath != null) {
            create("release") {
                storeFile = rootProject.file(releaseStorePath)
                storePassword = releaseStorePass
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPass
            }
        }
    }

    val enableCoverage = providers.gradleProperty("enableCoverage").orNull.toBoolean() ||
        gradle.startParameter.taskNames.any { it.contains("jacoco", ignoreCase = true) }

    buildTypes {
        debug {
            enableUnitTestCoverage = enableCoverage
        }
        create("benchmark") {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                null
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }
}

gradle.taskGraph.whenReady {
    val requestsReleasePackaging = allTasks.any { task ->
        task.project == project &&
            task.name in setOf(
                "assembleRelease",
                "bundleRelease",
                "packageRelease",
                "signReleaseBundle",
                "validateSigningRelease"
            )
    }
    if (requestsReleasePackaging && !hasReleaseSigning) {
        throw GradleException(
            "Release signing is not configured for ${project.path}. " +
                "Configure keystore.properties or WAVEBRIDGE_KEYSTORE_* environment variables."
        )
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.hiddenapibypass)
    implementation(libs.zxing.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions {
    unitTests.isIncludeAndroidResources = true
    unitTests.isReturnDefaultValues = true
    unitTests.all {
        it.maxHeapSize = "768m"
        it.maxParallelForks = 1
        it.jvmArgs("-XX:TieredStopAtLevel=1", "-XX:ReservedCodeCacheSize=96m")
        it.extensions.configure(org.gradle.testing.jacoco.plugins.JacocoTaskExtension::class.java) {
            isIncludeNoLocationClasses = true
            excludes = listOf("jdk.internal.*")
        }
        it.testLogging {
            events("passed", "skipped", "failed")
        }
    }
}

tasks.register<JacocoReport>("jacocoDebugUnitTestReport") {
    dependsOn("testDebugUnitTest")
    reports {
        xml.required.set(true)
        csv.required.set(true)
        html.required.set(true)
    }
    val excludes = listOf(
        "**/R.class", "**/R$*.class", "**/BuildConfig.*", "**/Manifest*.*",
        "**/*ComposableSingletons*.*", "**/*_Factory*.*", "**/*Stub*.class"
    )
    classDirectories.setFrom(
        files(
            fileTree(layout.buildDirectory.dir("tmp/kotlin-classes/debug")) { exclude(excludes) }
        )
    )
    sourceDirectories.setFrom(files("src/main/kotlin"))
    executionData.setFrom(
        fileTree(layout.buildDirectory) {
            include(
                "jacoco/testDebugUnitTest.exec",
                "outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec"
            )
        }
    )
}
