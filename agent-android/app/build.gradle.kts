import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.licensee)
}

android {
    namespace = "com.mdmesh.agent"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mdmesh.agent"
        minSdk = 24
        targetSdk = 35
        // Release CI overrides these from the git tag (see release/version.sh); the defaults are the
        // dev/debug values. versionCode must stay monotonic across the scheme switch (115 > 16).
        versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 16
        versionName = (project.findProperty("versionName") as String?) ?: "0.1.15"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        
        val envBaseUrl = (project.findProperty("mdmBaseUrl") as? String)
            ?.takeIf { it.isNotBlank() }
            ?: System.getenv("MDM_BASE_URL").orEmpty()
        val envEnrollToken = (project.findProperty("mdmEnrollToken") as? String)
            ?.takeIf { it.isNotBlank() }
            ?: System.getenv("MDM_ENROLL_TOKEN").orEmpty()
        val envHidePackages = (project.findProperty("mdmHidePackages") as? String)
            ?.takeIf { it.isNotBlank() }
            ?: System.getenv("MDM_HIDE_PACKAGES").orEmpty()
        buildConfigField("String", "MDM_BASE_URL", "\"$envBaseUrl\"")
        buildConfigField("String", "MDM_ENROLL_TOKEN", "\"$envEnrollToken\"")
        buildConfigField("String", "MDM_HIDE_PACKAGES", "\"$envHidePackages\"")


        // The agent is English-only (app/src/main/res/values). Drop the libraries' translations (AppCompat's
        // action-bar and search strings, which no agent screen shows): about -105 KB in the release APK.
        resourceConfigurations += "en"
    }

    signingConfigs {
        // DEBUG: self-signed debug key. A custom DPC must be signed consistently
        // because the Device-Owner binding is tied to the signing certificate; a
        // signature change after provisioning breaks the DO relationship.
        getByName("debug") {
            // Uses the standard Android debug keystore (~/.android/debug.keystore).
        }

        // RELEASE: read from env / a keystore file. Values come from the
        // environment so secrets never live in the repo.
        // TODO(keystore custody): decide where the release keystore lives (CI
        //   secret store / HSM) and who holds it. Re-signing a deployed DPC with a
        //   different key requires a factory reset of every enrolled device, so
        //   key loss is catastrophic — treat custody as a first-class concern.
        create("release") {
            val keystorePath = System.getenv("MDM_RELEASE_STORE_FILE")
            if (keystorePath != null) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("MDM_RELEASE_STORE_PASSWORD")
                keyAlias = System.getenv("MDM_RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("MDM_RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        getByName("debug") {
            applicationIdSuffix = ".debug"
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
        }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Only attach the release signing config when the env keystore exists,
            // so debug-only CI checkouts still configure.
            if (System.getenv("MDM_RELEASE_STORE_FILE") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true   // java.time on minSdk 24 (final dexing)
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        // Robolectric dialog tests inflate the app's real layouts, styles and drawables.
        unitTests.isIncludeAndroidResources = true
        // Robolectric keeps a sandbox per SDK and graphics mode for the whole run; with the accessibility tests'
        // (API 26 and 35, native graphics) that outgrows Gradle's 512 MB default.
        unitTests.all { it.maxHeapSize = "2g" }
        // The shared legibility vectors live outside the module: a change to them must rerun the tests.
        unitTests.all { it.inputs.file(rootProject.file("../proto/vectors/kiosk-scrim.json")) }
    }
}

// Licences (docs/licenses/policy.md). Every runtime dependency must be under a licence docs/licenses/allowed.txt lists,
// or the build fails (Licensee). The APK carries the report as assets/licenses/third-party.json, next to LICENSE.txt
// and NOTICE.txt from the repository root. desugar_jdk_libs (coreLibraryDesugaring) isn't on the runtime classpath
// Licensee reads: NOTICE lists it.
licensee {
    rootProject.file("../docs/licenses/allowed.txt").readLines()
        .map { it.substringBefore('#').trim() }
        // Licensee takes ids from the SPDX list only, not a LicenseRef- (the server's public-domain jars).
        .filter { it.isNotEmpty() && !it.startsWith("LicenseRef-") }
        .forEach { allow(it) }
    // The list is shared with the server and the console: most of it is for them.
    unusedAction(app.cash.licensee.UnusedAction.IGNORE)
    bundleAndroidAsset.set(true)
    androidAssetReportPath.set("licenses/third-party.json")
}

/** LICENSE and NOTICE from the repository root, as the APK's assets/licenses/LICENSE.txt and NOTICE.txt. */
abstract class LicenceAssets : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val files: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val dir = outputDir.get().dir("licenses").asFile
        dir.deleteRecursively()
        files.forEach { it.copyTo(dir.resolve("${it.name}.txt")) }
    }
}

androidComponents {
    onVariants { variant ->
        val licenceAssets = tasks.register<LicenceAssets>("${variant.name}LicenceAssets") {
            files.from(rootProject.file("../LICENSE"), rootProject.file("../NOTICE"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(licenceAssets, LicenceAssets::outputDir)
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    implementation(project(":proto"))
    implementation(project(":core"))
    implementation(project(":policy"))
    implementation(project(":oem"))
    implementation(project(":kiosk"))
    implementation(project(":remote"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.kotlinx.coroutines.android)

    // WorkManager (scheduling check-in)
    implementation(libs.work.runtime.ktx)

    // DI
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.work)
    ksp(libs.hilt.work.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    // Writes DataStore files as the agent does (StoreCorruption), to damage them like a power loss.
    testImplementation(libs.datastore.preferences)
    testImplementation(libs.androidx.test.core)
    // ATF's view builder loads MaterialButton, so Material comes along (test classpath only); Espresso isn't used.
    testImplementation(libs.accessibility.test.framework) {
        exclude(group = "androidx.test.espresso")
    }
    testImplementation(libs.kotlinx.coroutines.test)
    // WorkManagerTestInitHelper: the lock-task callbacks queue the kiosk guard's reconcile.
    testImplementation(libs.work.testing)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
