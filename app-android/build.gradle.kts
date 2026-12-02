plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.sqldelight)
}

android {
    namespace = "io.github.wellnoted.batchwise"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.wellnoted.batchwise"
        minSdk = 26
        targetSdk = 37
        versionCode = 3
        versionName = "0.2.1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    androidResources {
        // foods.sqlite is copied out on first run; keep it uncompressed so the copy is a straight stream.
        noCompress += "sqlite"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    jvmToolchain(17)
}

sqldelight {
    databases {
        create("AppDatabase") {
            packageName.set("io.github.wellnoted.batchwise.db")
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.exifinterface)

    implementation(libs.sqldelight.android.driver)
    implementation(libs.sqldelight.coroutines)
    // The USDA database uses FTS5, which Android's system SQLite doesn't ship. The bundled build has it.
    implementation(libs.androidx.sqlite)
    implementation(libs.androidx.sqlite.bundled)

    implementation(libs.coil.compose)
    // Pairing: draw the QR another phone scans, and scan one (Google's code scanner needs no camera permission).
    implementation(libs.qrcodegen)
    implementation(libs.play.services.code.scanner)
    // In-app assistant: Claude through the official SDK; OpenAI, Gemini and Ollama over their HTTP APIs.
    implementation(libs.anthropic.java)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(kotlin("test-junit"))
    testImplementation(libs.junit)
    testImplementation(libs.sqldelight.sqlite.driver)
    testImplementation(libs.sqlite.jdbc)
    testImplementation(libs.kotlinx.coroutines.test)
    // Sync tests run the real server in-process and talk to it over HTTP.
    testImplementation(project(":server"))
    testImplementation(platform(libs.ktor.bom))
    testImplementation(libs.ktor.server.cio)
}
