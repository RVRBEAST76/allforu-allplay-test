import com.android.build.gradle.BaseExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

buildscript {
    repositories {
        google()
        mavenCentral()
    }

    dependencies {
        classpath("com.android.tools.build:gradle:8.7.3")
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.0")
    }
}

allprojects {
    repositories {
        google()
        mavenCentral()
    }
}

fun Project.android(configuration: BaseExtension.() -> Unit) = extensions.getByName<BaseExtension>("android").configuration()

subprojects {
    apply(plugin = "com.android.library")
    apply(plugin = "kotlin-android")

    android {
        namespace = "com.example"

        defaultConfig {
            minSdk = 21
            compileSdkVersion(35)
            targetSdk = 35
        }

        compileOptions {
            sourceCompatibility = JavaVersion.VERSION_1_8
            targetCompatibility = JavaVersion.VERSION_1_8
        }

        tasks.withType<KotlinJvmCompile> {
            compilerOptions {
                jvmTarget.set(JvmTarget.JVM_1_8) // Required
                freeCompilerArgs.addAll(
                    "-Xno-call-assertions",
                    "-Xno-param-assertions",
                    "-Xno-receiver-assertions"
                )
            }
        }
    }

    dependencies {
        val implementation by configurations
        val compileOnly by configurations

        // CloudStream API stubs (vendored, no network needed)
        compileOnly(files("$rootDir/libs/cloudstream.jar"))
        // okhttp/okio/NiceHttp for compile only (app provides them at runtime)
        compileOnly(files("$rootDir/libs/okhttp-4.12.0.jar"))
        compileOnly(files("$rootDir/libs/okio-jvm-3.6.0.jar"))
        compileOnly(files("$rootDir/libs/NiceHttp-0.4.11.jar"))
        // NewPipeExtractor: bundled by the CloudStream app at runtime (used by the
        // built-in YoutubeExtractor and the reference YouTube plugin). compileOnly.
        compileOnly(files("$rootDir/libs/NewPipeExtractor-v0.26.3.jar"))
        // kotlinx-coroutines: provided by the app at runtime; needed at compile
        // time for async/awaitAll parallel fetches. compileOnly.
        compileOnly(files("$rootDir/libs/kotlinx-coroutines-core-jvm-1.7.3.jar"))

        // These dependencies can include any of those which are added by the app,
        // but you don't need to include any of them if you don't need them.
        // https://github.com/recloudstream/cloudstream/blob/master/app/build.gradle.kts
        implementation(kotlin("stdlib")) // Adds Standard Kotlin Features
        implementation("org.jsoup:jsoup:1.18.3") // HTML Parser
        // IMPORTANT: Do not bump Jackson above 2.13.1, as newer versions will
        // break compatibility on older Android devices.
        implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.13.1") // JSON Parser
    }
}

task<Delete>("clean") {
    delete(rootProject.layout.buildDirectory)
}