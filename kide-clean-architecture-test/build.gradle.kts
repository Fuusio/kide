plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.maven.publish)
}

kotlin {
    explicitApiWarning()

    compilerOptions {
        freeCompilerArgs.add("-Xreturn-value-checker=full")
    }

    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation()

    jvm()
    iosArm64()
    iosSimulatorArm64()

    android {
        namespace = "org.fuusio.kide.cleanarchitecture.test"
        compileSdk = libs.versions.compileSdk.get().toInt()
        minSdk = libs.versions.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":kide-clean-architecture"))
            api(libs.turbine)
            api(libs.kotlin.test)
            api(libs.kotlinx.coroutines.test)
        }
    }
}
