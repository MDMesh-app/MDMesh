plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

// The DevicePolicyManager writes :policy and :kiosk share. A leaf: it depends on no other module.
android {
    namespace = "com.mdmesh.devicepolicy"
    compileSdk = 35

    defaultConfig {
        minSdk = 24
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}

// Proves config/detekt/dpm-writes.yml still finds each way to call a gated setter: detekt must report exactly the
// fixture's lines that end in `// found`. It runs with every detektDebug, on the classpath detektDebug uses.
val dpmWritesFixture = tasks.register<io.gitlab.arturbosch.detekt.Detekt>("dpmWritesFixture") {
    val fixture = rootProject.file("config/detekt/dpm-writes-fixture.kt")
    source(fixture)
    config.setFrom(rootProject.file("config/detekt/dpm-writes.yml"))
    classpath.setFrom(tasks.named<io.gitlab.arturbosch.detekt.Detekt>("detektDebug").get().classpath)
    ignoreFailures = true
    val report = layout.buildDirectory.file("reports/detekt/dpmWritesFixture.xml")
    reports.xml {
        required.set(true)
        outputLocation.set(report)
    }
    doLast {
        val expected = fixture.readLines().withIndex().filter { it.value.endsWith("// found") }.map { it.index + 1 }
        val found = Regex("""line="(\d+)"""").findAll(report.get().asFile.readText()).map { it.groupValues[1].toInt() }
        check(found.toList().sorted() == expected) { "detekt reported lines ${found.toList()} of $fixture, not $expected" }
    }
}
tasks.matching { it.name == "detektDebug" }.configureEach { dependsOn(dpmWritesFixture) }
