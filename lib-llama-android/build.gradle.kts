import java.util.Properties

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.jetbrains.kotlin.android)
}

// llama.dir: llama.cpp source (tag b9574). Default: a llama.cpp-master folder beside this project.
// cxx.dir: optional short path for native build files. Windows limits paths to 260 characters.
// cxx.jobs: optional limit on files compiled at once, for a PC low on memory.
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
val llamaDir: String = localProps.getProperty("llama.dir")
    ?: rootProject.file("../llama.cpp-master").absolutePath
val cxxDir: String? = localProps.getProperty("cxx.dir")
val cxxJobs: String? = localProps.getProperty("cxx.jobs")

android {
    namespace = "com.arm.aichat"
    compileSdk = 35

    ndkVersion = "29.0.13113456"

    defaultConfig {
        minSdk = 26

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")

        ndk {
             abiFilters += listOf("arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                arguments += "-DLLAMA_DIR=${llamaDir.replace('\\', '/')}"
                cxxJobs?.let {
                    arguments += "-DCMAKE_JOB_POOLS=compile=$it"
                    arguments += "-DCMAKE_JOB_POOL_COMPILE=compile"
                }
                arguments += "-DCMAKE_BUILD_TYPE=Release"

                arguments += "-DBUILD_SHARED_LIBS=ON"
                arguments += "-DLLAMA_BUILD_COMMON=ON"
                arguments += "-DLLAMA_OPENSSL=OFF"

                arguments += "-DGGML_NATIVE=OFF"
                arguments += "-DGGML_BACKEND_DL=ON"
                arguments += "-DGGML_CPU_ALL_VARIANTS=ON"
                arguments += "-DGGML_LLAMAFILE=OFF"
            }
        }
        aarMetadata {
            minCompileSdk = 26
        }
    }
    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
            cxxDir?.let { buildStagingDirectory = file(it) }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }

        compileOptions {
            targetCompatibility = JavaVersion.VERSION_17
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    publishing {
        singleVariant("release") {
            withJavadocJar()
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
}
