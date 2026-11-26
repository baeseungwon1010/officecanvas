// The web version: the library's PDF converter compiled to WebAssembly, behind a page that runs it
// in a Web Worker. `./gradlew :web:site` writes the static site to web/build/site (no bundler).
plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

kotlin {
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        outputModuleName = "officecanvas"
        browser()
        binaries.executable()
    }
    sourceSets {
        wasmJsMain.dependencies { implementation(project(":officecanvas")) }
    }
}

val site by tasks.registering(Sync::class) {
    description = "The static site: the pages and the optimized module."
    val optimize = tasks.named("compileProductionExecutableKotlinWasmJsOptimize")
    dependsOn(optimize)
    from(layout.projectDirectory.dir("site"))
    from(layout.buildDirectory.dir("compileSync/wasmJs/main/productionExecutable/optimized")) {
        include("*.mjs", "*.wasm")
    }
    into(layout.buildDirectory.dir("site"))
}
