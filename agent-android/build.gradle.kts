// Root build script. Plugins are declared here `apply false` so that the version
// catalog pins one version fleet-wide; each module opts in via its own build script.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.licensee) apply false
    alias(libs.plugins.detekt)
}

// One root-level detekt run over every module's sources (one JVM, one report) instead of a
// per-module task. No type resolution: plain `detekt` is fast and needs no compiled classpath.
// Pre-existing findings live in the baseline; new code must be clean. Regenerate the baseline only
// when deliberately accepting findings: ./gradlew detektBaseline
detekt {
    buildUponDefaultConfig = true
    parallel = true
    baseline = file("config/detekt/baseline.xml")
    source.setFrom(files(subprojects.map { "${it.projectDir}/src" }))
}

// The DevicePolicyManager setters DpmWrites gates may be called from DpmWrites only. Finding a call needs its
// receiver's type, so each Android module's detektDebug runs that one rule (config/detekt/dpm-writes.yml).
subprojects {
    pluginManager.withPlugin("com.android.base") {
        apply(plugin = "io.gitlab.arturbosch.detekt")
        extensions.configure<io.gitlab.arturbosch.detekt.extensions.DetektExtension> {
            config.setFrom(rootProject.file("config/detekt/dpm-writes.yml"))
        }
        tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach { jvmTarget = "17" }
        tasks.named("detekt") { enabled = false } // without types the rule finds nothing; the root detekt runs the rest
        tasks.named("check") { dependsOn("detektDebug") }
    }
}

tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
    jvmTarget = "17"
    reports {
        html.required.set(true)
        xml.required.set(false)
        txt.required.set(false)
        sarif.required.set(false)
        md.required.set(false)
    }
}
tasks.withType<io.gitlab.arturbosch.detekt.DetektCreateBaselineTask>().configureEach {
    jvmTarget = "17"
}
