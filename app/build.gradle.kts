plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.example.ptt"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.ptt"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // LiteRT-LM весит ~20 МБ на каждую ABI. Оставляем только ARM-устройства:
        // реальные телефоны (Huawei nova 12s, Samsung S23) - arm64-v8a,
        // x86_64 нужен только для эмуляторов на ПК.
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    /**
     * Модели не упаковываются со сжатием.
     *
     * SuryaDetector.materializeModel копирует модель из assets в кэш и
     * передаёт ONNX Runtime ПУТЬ к файлу, а не массив байт: модель
     * 146.7 МБ не влезает в heap (на Samsung SM-M526B лимит 256 МБ,
     * падало с OutOfMemoryError).
     *
     * Копирование требует AssetManager.openFd, а он работает только
     * с несжатыми файлами — иначе FileNotFoundException «This file can
     * not be opened as a file descriptor; it is probably compressed».
     *
     * Потери размера нет: ONNX и .litertlm уже сжаты внутренне,
     * дефлейт их почти не уменьшает.
     */
    androidResources {
        noCompress += listOf("onnx", "litertlm", "yml")
    }
}

dependencies {
    implementation(libs.activity.ktx)
    implementation(libs.appcompat)
    implementation(libs.constraintlayout)
    implementation(libs.material)
    implementation(libs.recyclerview)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.litertlm.android)
    implementation(project(":ppocr-sdk"))
    testImplementation(libs.junit)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(libs.ext.junit)
}