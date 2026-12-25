plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.jihoon.aikoreanboard"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.jihoon.aikoreanboard"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "1.3"
    }

    signingConfigs {
        // v1.3 고정 디버그 키스토어: 모든 Actions 빌드가 항상 같은 인증서로 서명된다.
        // -> v1.3 위에 v1.4+ 를 삭제 없이 덮어쓰기 업데이트할 수 있다. (alias androiddebugkey / 비밀번호 android)
        getByName("debug") {
            storeFile = file("fixed-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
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
        viewBinding = false
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
