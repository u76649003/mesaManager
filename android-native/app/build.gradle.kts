import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
}

val localProps = Properties()
val localPropsFile = rootProject.file("local.properties")
if (localPropsFile.exists()) localProps.load(localPropsFile.inputStream())

// ABIs for the llama.cpp native library. Default: real devices (arm64 + 32-bit ARM).
// Emulator / CI testing: ./gradlew -Pllama.abis=arm64-v8a,armeabi-v7a,x86_64 ...
val llamaAbis: List<String> = (project.findProperty("llama.abis") as String?)
    ?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
    ?: listOf("arm64-v8a", "armeabi-v7a")

android {
    namespace = "com.mesamanager.native_app"
    compileSdk = 35
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.mesamanager.native_app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0-and001"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }
        buildConfigField("String", "SUPABASE_URL", "\"${localProps.getProperty("supabase.url", "")}\"")
        buildConfigField("String", "SUPABASE_ANON_KEY", "\"${localProps.getProperty("supabase.anon_key", "")}\"")

        ndk { abiFilters += llamaAbis }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_static",
                    // 16 KB page-size compatibility (required for Android 15+ devices)
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
                    "-DCMAKE_BUILD_TYPE=Release",
                )
                cppFlags += listOf("-std=c++17")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // AND-006: distribution channels for the on-device assistant model.
    //  - play:   .aab for Play Store; model in the "ai_model" asset pack (fast-follow).
    //            ./gradlew :app:bundlePlayRelease
    //  - direct: .apk outside Play Store; model packaged inside the APK assets.
    //            ./gradlew :app:assembleDirectRelease
    flavorDimensions += "distribution"
    productFlavors {
        create("play") {
            dimension = "distribution"
            buildConfigField("String", "MODEL_DELIVERY", "\"pad\"")
        }
        create("direct") {
            // Explicit USB mode for disposable local Supabase via adb reverse.
            // Never redirect a hosted project's credentials to a local listener.
            if (providers.gradleProperty("direct.adbReverse").orNull == "true") {
                val url = localProps.getProperty("supabase.url", "").trim()
                require(Regex("""http://(10\.0\.2\.2|127\.0\.0\.1|localhost):[0-9]{1,5}/?""").matches(url)
                    && url.trimEnd('/').substringAfterLast(':').toInt() in 1..65535) {
                    "direct.adbReverse requires an explicit local Supabase HTTP URL and port"
                }
                val port = url.trimEnd('/').substringAfterLast(':')
                buildConfigField("String", "SUPABASE_URL", "\"http://127.0.0.1:$port\"")
            }
            dimension = "distribution"
            buildConfigField("String", "MODEL_DELIVERY", "\"bundled\"")
        }
    }
    assetPacks += ":ai_model"
    sourceSets {
        getByName("direct") { assets.srcDir("../ai_model/src/main/assets") }
    }
    androidResources {
        // GGUF is already quantised: storing it uncompressed makes the first-run copy a plain stream.
        noCompress += "gguf"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            // llama.cpp is unusably slow at -O0; always build the native lib optimised.
            externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } }
        }
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Kotlin 2.x usa el plugin compose, no kotlinCompilerExtensionVersion
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/INDEX.LIST"
            excludes += "/META-INF/io.netty.versions.properties"
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

    val supabaseBom = platform("io.github.jan-tennert.supabase:bom:3.0.3")
    implementation(supabaseBom)
    implementation("io.github.jan-tennert.supabase:postgrest-kt")
    implementation("io.github.jan-tennert.supabase:auth-kt")
    implementation("io.github.jan-tennert.supabase:realtime-kt")

    implementation("io.ktor:ktor-client-android:3.0.3")

    // Play Asset Delivery: fast-follow pack with the assistant model (flavor "play").
    implementation("com.google.android.play:asset-delivery:2.2.2")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.6.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}

// Release artefacts must ship the model: fetch + verify it before building them.
tasks.configureEach {
    if (name == "prePlayReleaseBuild" || name == "preDirectReleaseBuild") {
        dependsOn(":ai_model:fetchAiModel")
    }
}
