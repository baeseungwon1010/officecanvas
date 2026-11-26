pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    // (Kotlin's WebAssembly build adds its own repositories, for Node.js and Binaryen.)
    repositoriesMode.set(RepositoriesMode.PREFER_PROJECT)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "officecanvas"
include(":officecanvas", ":sample", ":web")
