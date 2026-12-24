plugins {
    id("com.android.application") version "8.13.2"
}

android {
    namespace = "io.github.azip52.nativefloating"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.azip52.nativefloating"
        minSdk = 36
        targetSdk = 36
        versionCode = 10
        versionName = "0.1.0-dev.10"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Compile against the API classes. LSPosed supplies them at runtime.
val xposedApiAar by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}

val xposedApiDirectory = layout.buildDirectory.dir("compile-only/libxposed")
val extractXposedApi by tasks.registering(Sync::class) {
    from(xposedApiAar.elements.map { artifacts -> artifacts.map { zipTree(it.asFile) } }) {
        include("classes.jar")
    }
    into(xposedApiDirectory)
}

dependencies {
    xposedApiAar("io.github.libxposed:api:101.0.1@aar")
    compileOnly(files(xposedApiDirectory.map { it.file("classes.jar") }).builtBy(extractXposedApi))
    testImplementation("junit:junit:4.13.2")
}
