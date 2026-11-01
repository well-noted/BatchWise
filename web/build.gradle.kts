import java.util.zip.GZIPOutputStream

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// The browser app, served by the server at /app/. Kotlin/JS compiles to ES modules in Gradle's JVM, and the
// browser loads them as they are: no Node, npm or bundler in the build. Node only runs the tests (jsNodeTest),
// and the Kotlin Gradle plugin downloads it the first time.
kotlin {
    js(IR) {
        outputModuleName.set("batchwise-web")
        nodejs()
        binaries.executable()
        useEsModules()
        compilerOptions { target.set("es2015") }
    }

    sourceSets {
        jsMain.dependencies {
            implementation(project(":core"))
            implementation(libs.compose.html.core)
            implementation(libs.compose.runtime)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
        jsTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

/** The app as the server serves it: compiled modules, the page, styles and icons, each with a gzip copy. */
val webApp by tasks.registering(Sync::class) {
    val link = tasks.named<org.jetbrains.kotlin.gradle.targets.js.ir.KotlinJsIrLink>("compileProductionExecutableKotlinJs")
    from(link.flatMap { it.destinationDirectory }) { include("*.mjs") }
    from("src/webapp")
    into(layout.buildDirectory.dir("webapp"))
    doLast {
        destinationDir.walkTopDown().filter { it.isFile && !it.name.endsWith(".gz") }.forEach { f ->
            GZIPOutputStream(f.resolveSibling(f.name + ".gz").outputStream()).use { out -> f.inputStream().use { it.copyTo(out) } }
        }
    }
}
