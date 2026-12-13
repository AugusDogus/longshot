plugins {
    kotlin("jvm") version "2.4.21"
    application
}

// The model runs the app's own scroll measurement. Its sources reference android.graphics.Rect and
// AccessibilityNodeInfo only in types the model never loads, so the SDK's stub jar is enough to compile.
val androidJar = file("${System.getenv("ANDROID_HOME") ?: "${System.getProperty("user.home")}/Android/Sdk"}/platforms/android-35/android.jar")

sourceSets.main {
    java {
        srcDir("../../app/src/main/java")
        include("dev/longshot/pixel/ScrollMotion.java", "dev/longshot/pixel/Viewport.java", "dev/longshot/pixel/Target.java")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("dev.tear:tear-host:0.1.0")
    compileOnly(files(androidJar))
}

application {
    applicationName = "capture-model"
    mainClass.set("dev.longshot.pixel.CaptureModelKt")
}
