import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.library")
    id("maven-publish")
}

group = "io.github.baeseungwon1010"
version = "0.6.0"

kotlin {
    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
        publishLibraryVariants("release")
    }
    // JitPack publishes the Android library only (-Pofficecanvas.androidOnly): its coordinates
    // (com.github.baeseungwon1010:officecanvas) take every published module, and an Android app can't
    // resolve the WebAssembly one. The web build compiles the library from source.
    if (!providers.gradleProperty("officecanvas.androidOnly").isPresent) {
        @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
        wasmJs { browser() }
    }
    sourceSets {
        androidMain { kotlin.srcDir("src/main/java") }
        val androidUnitTest by getting {
            kotlin.srcDir("src/test/java")
            dependencies {
                implementation("junit:junit:4.13.2")
                implementation("org.robolectric:robolectric:4.13")
            }
        }
    }
}

android {
    namespace = "io.github.baeseungwon1010.officecanvas"
    compileSdk = 34

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}

tasks.withType<Test>().configureEach {
    // (Room for big documents parsed twice over, by the JDK and by ours, in XmlParserTest.)
    maxHeapSize = "2g"
    listOf("officecanvas.input", "officecanvas.output", "officecanvas.longSide", "officecanvas.fuzz", "officecanvas.fuzzSeed", "officecanvas.format", "officecanvas.xmlCorpus", "officecanvas.jpegCorpus").forEach { key ->
        project.findProperty(key)?.let { systemProperty(key, it) }
    }
}
