import java.util.Properties
import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
}

val localProps = Properties()
val localPropsFile = rootProject.file("local.properties")
if (localPropsFile.exists()) localProps.load(localPropsFile.inputStream())

// API host per build type. Debug targets the emulator's host machine by default;
// release targets production. Override with -PapiBaseUrl.debug=..., the
// MESAMANAGER_API_BASE_URL_DEBUG/_RELEASE env vars or api.base_url.debug/.release
// in local.properties (e.g. a staging URL) without editing code.
fun apiBaseUrl(buildType: String, default: String): String {
    val url = providers.gradleProperty("apiBaseUrl.$buildType")
        .orElse(providers.environmentVariable("MESAMANAGER_API_BASE_URL_${buildType.uppercase()}"))
        .getOrElse(localProps.getProperty("api.base_url.$buildType", default))
        .trimEnd('/')
    val uri = URI(url)
    val localHttp = uri.scheme == "http" && uri.host in setOf("10.0.2.2", "localhost", "127.0.0.1")
    require((uri.scheme == "https" || (buildType == "debug" && localHttp)) && uri.host != null &&
        uri.userInfo == null && uri.path.isEmpty() && uri.query == null && uri.fragment == null) {
        "apiBaseUrl.$buildType must be an HTTPS origin (debug may use a local HTTP host)"
    }
    return url
}
val debugApiBaseUrl = apiBaseUrl("debug", "http://10.0.2.2:3000")
val releaseApiBaseUrl = apiBaseUrl("release", "https://mesa-manager.vercel.app")

android {
    namespace = "com.mesamanager.native_app"
    compileSdk = 35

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
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("String", "API_BASE_URL", "\"$debugApiBaseUrl\"")
        }
        release {
            isMinifyEnabled = true
            buildConfigField("String", "API_BASE_URL", "\"$releaseApiBaseUrl\"")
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

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.6.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
