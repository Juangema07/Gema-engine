plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

kotlin {
    jvmToolchain(17)
    sourceSets.main {
        kotlin.srcDir("../app/src/main/java")
        kotlin.include(
            "com/gema/engine/EngineCore.kt",
            "com/gema/engine/LoopSubdivision.kt",
            "com/gema/engine/desktop/**"
        )
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material)
    implementation(compose.foundation)
    implementation(compose.runtime)
    implementation(compose.ui)
    implementation("org.json:json:20240303")
}

compose.desktop {
    application {
        mainClass = "com.gema.engine.desktop.MainKt"
        nativeDistributions {
            packageName = "Gema Engine"
            packageVersion = "1.0.0"
            targetFormats(
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Msi,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Deb,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Dmg
            )
        }
    }
}
