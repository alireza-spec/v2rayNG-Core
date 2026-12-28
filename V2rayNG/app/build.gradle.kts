import com.android.build.api.variant.BuildConfigField
import com.android.build.api.variant.FilterConfiguration
import org.gradle.api.artifacts.transform.InputArtifact
import org.gradle.api.artifacts.transform.TransformAction
import org.gradle.api.artifacts.transform.TransformOutputs
import org.gradle.api.artifacts.transform.TransformParameters
import org.gradle.api.attributes.Attribute
import org.gradle.api.file.FileSystemLocation
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    id("com.jaredsburrows.license")
}


val stripGoClasses = Attribute.of("silcong.stripGoClasses", Boolean::class.javaObjectType)

// Persistent SilcoNG signing identity, release build type only (see
// SIGNING.md at the repo root). Without these env vars the release APK is
// left unsigned rather than signed with a throwaway key, and CI release
// runs fail before building; the debug build type never uses this config.
// CI supplies the keystore from GitHub secrets; the values never live in
// the repo. A partial set is a hard error, never a silent fallback.
val silcongSigningEnv = listOf(
    "SILCONG_KEYSTORE_PATH",
    "SILCONG_KEYSTORE_PASSWORD",
    "SILCONG_KEY_ALIAS",
    "SILCONG_KEY_PASSWORD"
).associateWith { providers.environmentVariable(it).orNull }
val silcongSigningPresent = silcongSigningEnv.filterValues { !it.isNullOrBlank() }
val hasSilcongSigning = silcongSigningPresent.size == silcongSigningEnv.size
if (silcongSigningPresent.isNotEmpty() && !hasSilcongSigning) {
    throw GradleException(
        "Partial SilcoNG signing configuration: missing " +
            (silcongSigningEnv.keys - silcongSigningPresent.keys).joinToString(", ") +
            ". Set all four env vars or none (see SIGNING.md)."
    )
}

android {
    namespace = "com.v2ray.ang"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    // Match CI by default: the NDK strips jniLibs, so its version affects APK bytes.
    // Keep the override for builds that intentionally select a different NDK.
    ndkVersion = providers.gradleProperty("NDK_VERSION").getOrElse("30.0.16248370")

    defaultConfig {
        applicationId = "app.silcong.vpn"
        minSdk = 24
        targetSdk = 37
        versionCode = 17
        versionName = "1.1.10"

        val abiFilterList = providers.gradleProperty("ABI_FILTERS").orNull?.split(';')
        splits {
            abi {
                isEnable = true
                reset()
                if (!abiFilterList.isNullOrEmpty()) {
                    include(*abiFilterList.toTypedArray())
                } else {
                    include(
                        "arm64-v8a",
                        "armeabi-v7a",
                        "x86_64",
                        "x86"
                    )
                }
                isUniversalApk = abiFilterList.isNullOrEmpty()
            }
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasSilcongSigning) {
            create("silcong") {
                storeFile = file(silcongSigningEnv.getValue("SILCONG_KEYSTORE_PATH")!!)
                storePassword = silcongSigningEnv.getValue("SILCONG_KEYSTORE_PASSWORD")
                keyAlias = silcongSigningEnv.getValue("SILCONG_KEY_ALIAS")
                keyPassword = silcongSigningEnv.getValue("SILCONG_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            // Never production-signed: debug always uses AGP's default debug
            // keystore, even when the release signing env vars are present,
            // so a debug APK can never be mistaken for (or installed over)
            // a published release. CI publishes the release variant.
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // The only build type carrying the persistent identity; without
            // the env vars the release APK is left unsigned rather than
            // signed with a throwaway key.
            if (hasSilcongSigning) {
                signingConfig = signingConfigs.getByName("silcong")
            }
        }
    }

    flavorDimensions.add("distribution")
    productFlavors {
        create("fdroid") {
            dimension = "distribution"
            applicationIdSuffix = ".fdroid"
        }
        create("playstore") {
            dimension = "distribution"
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.directories.add("libs")
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    androidResources {
        generateLocaleConfig = true
        localeFilters += listOf(
            "en",
            "zh-rCN",
            "zh-rTW",
            "vi",
            "ru",
            "fa",
            "ar",
            "az",
            "bn",
            "bqi-rIR",
            "pt-rBR",
            "pt-rPT",
            "ps"
        )
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            // No pickFirsts for libgojni.so: CI renames Psiphon's copy to
            // libpsiphon.so (see build.yml), so a duplicate here is a real
            // clash and must fail the build, not silently drop a runtime.
        }
    }

    testOptions {
        unitTests.all {
            it.useJUnitPlatform()
            // Treat Jupiter discovery warnings as failures: JUnit 4 failed on an invalid @Test
            // method, such as one that returns a value, while Jupiter only warns and skips it.
            // The key is @API(status = EXPERIMENTAL) in JUnit 6; after a JUnit upgrade, check
            // that a temporary `@Test fun probe() = 1` still fails the unit test task.
            it.systemProperty("junit.platform.discovery.issue.severity.critical", "WARNING")
        }
    }

}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

androidComponents {
    onVariants { variant ->
        val isFdroid = variant.productFlavors.any { it.first == "distribution" && it.second == "fdroid" }
        val distribution = if (isFdroid) "F-Droid" else "Play Store"
        checkNotNull(variant.buildConfigFields) { "BuildConfig must be enabled for ${variant.name}" }.put(
            "DISTRIBUTION",
            BuildConfigField("String", "\"$distribution\"", null)
        )
        val distributionSuffix = if (isFdroid) "-fdroid" else ""
        val abiVersionCodes = mapOf(
            "armeabi-v7a" to 2, "arm64-v8a" to 1, "x86" to 4, "x86_64" to 3, "universal" to 0
        )

        variant.outputs.forEach { output ->
            val abi = output.filters.firstOrNull { it.filterType == FilterConfiguration.FilterType.ABI }
                ?.identifier ?: "universal"
            output.outputFileName.set(output.versionName.map { versionName ->
                "SilcoNG_${versionName}${distributionSuffix}_${abi}.apk"
            })

            val abiVersionCode = abiVersionCodes[abi] ?: return@forEach
            val baseVersionCode = output.versionCode.get()
            // Preserve the published version-code ranges for in-place updates.
            output.versionCode.set(
                if (isFdroid) 5_000_000 + 100 * baseVersionCode + abiVersionCode
                else 4_000_000 + baseVersionCode
            )
        }
    }
}

dependencies {
    val artifactType = Attribute.of("artifactType", String::class.java)
    registerTransform(StripGoClassesTransform::class) {
        from.attribute(artifactType, "aar").attribute(stripGoClasses, true)
        to.attribute(artifactType, "aar").attribute(stripGoClasses, false)
    }

    // Core Libraries
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))

    // AndroidX Core Libraries
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)

    // Compose Libraries
    implementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(platform(libs.androidx.compose.bom))

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.tv.material)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coil.compose)

    // No @Preview in src/ today; preview tooling stays debug-only so it
    // never ships in the release APK.
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.tooling.preview)

    // Data and Storage Libraries
    implementation(libs.mmkv.static)
    implementation(libs.gson)
    implementation(libs.okhttp)
    // Psiphon AAR prepared in CI (go classes stripped, native lib
    // renamed to libpsiphon.so), in libs/

    // Reactive and Utility Libraries
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.core)

    // QR Code: CameraX + ZXing
    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.compose)
    implementation(libs.core) // zxing core

    // AndroidX Lifecycle and Architecture Components
    implementation(libs.lifecycle.viewmodel.ktx)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.lifecycle.viewmodel.compose)

    // Background Task Libraries
    implementation(libs.work.runtime.ktx)
    implementation(libs.work.multiprocess)

    // Reorderable list
    implementation(libs.reorderable)

    // Testing Libraries
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    testImplementation(libs.mockito.core)
    testImplementation(libs.mockito.kotlin)
    coreLibraryDesugaring(libs.desugar.jdk.libs)
}
