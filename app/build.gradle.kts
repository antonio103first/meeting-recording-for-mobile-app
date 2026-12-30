import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.gms.google-services")
}

android {
    namespace = "com.krunventures.meetingrecorder"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.krunventures.meetingrecorder"
        minSdk = 26
        targetSdk = 35
        // 업데이트 시험용으로만 -PvcOverride=숫자
        versionCode = (project.findProperty("vcOverride") as String?)?.toInt() ?: 66
        versionName = "3.17.1"
        // 직원 공유용 빌드(-Pstaff)는 본당·단체회의 기능 제외
        buildConfigField("boolean", "PARISH", (!project.hasProperty("staff")).toString())
        // 자동 업데이트 채널 — 본인용과 직원용이 서로 다르다
        val channels = Properties().apply {
            val f = rootProject.file("update_channels.properties")
            if (f.exists()) f.inputStream().use { load(it) }
        }
        val channel = channels.getProperty(if (project.hasProperty("staff")) "staff" else "full", "")
        buildConfigField("String", "UPDATE_CHANNEL_ID", "\"$channel\"")
    }

    // 업데이트용 APK(-Pnoseed)는 API 키 시드를 넣지 않는다 (공개 링크에 올라가므로)
    if (project.hasProperty("noseed")) {
        androidResources { ignoreAssetsPattern = "seed_config.json" }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/license.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/notice.txt",
                "META-INF/INDEX.LIST",
                "META-INF/*.kotlin_module"
            )
        }
    }
}

dependencies {
    // ★ v3.14.0: JVM 단위 테스트 (SttLoopGuardTest)
    testImplementation("junit:junit:4.13.2")
    // Compose BOM — Android 16 호환 버전
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")

    // Room (SQLite)
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // Network
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.10.1")

    // Gemini API — OkHttp 직접 호출 (SDK 호환성 문제로 REST API 사용)

    // Google Drive API
    implementation("com.google.api-client:google-api-client-android:2.2.0")
    implementation("com.google.apis:google-api-services-drive:v3-rev20231128-2.0.0")
    implementation("com.google.auth:google-auth-library-oauth2-http:1.20.0")

    // Google Sign-In
    implementation("com.google.android.gms:play-services-auth:21.0.0")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // DataStore (settings)
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // DocumentFile (SAF 저장경로 지원)
    implementation("androidx.documentfile:documentfile:1.0.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
