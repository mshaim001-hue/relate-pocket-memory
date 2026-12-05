plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ai.relatedb.client"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // JNA's Android archive. The JVM jar ships desktop natives and the wrong loader.
    api("net.java.dev.jna:jna:5.19.1@aar")
    api("com.fasterxml.jackson.core:jackson-databind:2.23.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
}

val relateSources = file("src/main/java/ai/relatedb/Database.java")

tasks.named("preBuild").configure {
    doFirst {
        if (!relateSources.exists()) {
            throw GradleException(
                "Relate Java client sources are missing at ${relateSources.path}. " +
                    "Run scripts/build-relate-android.sh (or SKIP_NATIVE=1 for sources only).",
            )
        }
    }
}
