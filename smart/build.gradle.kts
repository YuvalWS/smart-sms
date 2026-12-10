// Everything SMS Manager adds on Android. A separate module, so upstream Fossify files barely change:
// its manifest is merged into :app, and it never depends on :app.
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
    id("org.jetbrains.kotlin.plugin.compose") version libs.versions.kotlin.get()
}

android {
    namespace = "app.smsmanager"
    compileSdk = libs.versions.app.build.compileSDKVersion.get().toInt()

    defaultConfig {
        minSdk = libs.versions.app.build.minimumSDK.get().toInt()
        consumerProguardFiles("consumer-rules.pro")
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        val javaVersion = JavaVersion.valueOf(libs.versions.app.build.javaVersion.get())
        sourceCompatibility = javaVersion
        targetCompatibility = javaVersion
    }

    sourceSets {
        getByName("main").java.directories.add("src/main/kotlin")
        getByName("debug").java.directories.add("src/debug/kotlin")
    }

    lint {
        lintConfig = rootProject.file("lint.xml")
    }
}

tasks.withType<KotlinCompile> {
    compilerOptions.jvmTarget.set(JvmTarget.fromTarget(libs.versions.app.build.kotlinJVMTarget.get()))
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// Where Fossify (through :app) already resolves a library, the same version is named here. Gradle takes the
// highest, so an upstream bump needs no change in this file.
dependencies {
    api(project(":engine"))

    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.compose.ui:ui:1.9.2")
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.compose.material:material-icons-extended:1.7.6")

    implementation("androidx.work:work-runtime-ktx:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:5.1.0")

    implementation(libs.bundles.room)
    ksp(libs.androidx.room.compiler)
}
