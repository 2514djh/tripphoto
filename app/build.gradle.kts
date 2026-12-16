plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "com.c.tripphoto"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.c.tripphoto"
        minSdk = 26
        targetSdk = 34
        versionCode = 5
        versionName = "3.2"
    }

    buildTypes {
        debug {
            // 保持包名不变，方便用户直接安装
        }
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources {
            excludes += "**/*.knm"
            excludes += "nonJvmMain/**"
            excludes += "commonMain/**"
            excludes += "META-INF/kotlin-project-structure-metadata.json"
        }
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = false
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    // ML Kit 本地模型版：模型打进 APK，不依赖 Google Play 服务，断网可跑
    // CI 版走 google() 标准依赖（本机 local-maven 的 mlkit-*-api  hack 不上云）
    implementation("com.google.mlkit:pose-detection:17.0.0")
    implementation("com.google.mlkit:face-detection:16.1.7")
    // 注：原用 Room，经实测 kapt 注解处理在低内存构建机上卡死，
    // 改为 SQLiteOpenHelper 直写（data/Db.kt），表结构与版本化字段不变
}
