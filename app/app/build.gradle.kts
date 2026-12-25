plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.arborsm.puddingroot"
    // Compose BOM 2026.12.00 (Compose 1.13.1) 要求 compileSdk >= 37.1。
    // 只写 compileSdk = 37 时 AGP 会自动下载 37.0，必须显式指定 minor。
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "dev.arborsm.puddingroot"
        minSdk = 33   // 无线调试需要 Android 11+；本包只面向 Android 16+ 的机型
        targetSdk = 36
        versionCode = 100
        versionName = "1.0.0"
        buildConfigField("String", "GITHUB_REPO", "\"Arborsm/pudding-root\"")
    }

    signingConfigs {
        create("ciRelease") {
            val path = System.getenv("KEYSTORE_PATH")
            if (!path.isNullOrBlank()) {
                storeFile = file(path)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            val hasCiKeystore = !System.getenv("KEYSTORE_PATH").isNullOrBlank()
            signingConfig = if (hasCiKeystore) {
                signingConfigs.getByName("ciRelease")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        jvmToolchain(21)
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(bom)
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")

    // 本机 adb 客户端：配对 + TLS 连接 + shell:/sync: 服务
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    // libadb 的 TLS 需要 Conscrypt（系统自带的 Conscrypt 属于隐藏 API）
    implementation("org.conscrypt:conscrypt-android:2.10.0")
    // 生成自签名 X509 证书（adb 密钥对用）。版本必须和 conscrypt-android 传递依赖的
    // bcprov 一致，否则会出现重复类。
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.81")
}
