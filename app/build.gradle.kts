plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.yg.comic"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.yg.comic"
        minSdk = 33 // This internal build uses the RC02 blur library.
        targetSdk = 35
        versionCode = 408
        versionName = "0.2.0"
        vectorDrawables { useSupportLibrary = true }
        ndk {
            // 闁告瑦鍨电粩鐑藉礌閸涱厼娑ч悽顖ゅ濠€锟犲嫉?arm64闁挎稒绋掑﹢浼村捶閻楀煬渚€骞忛悢閿嬬彜閻庡湱鍋炵粊鎾籍閺堢數鐐?-PincludeEmulatorAbi 闁告梻濮村ú?x86_64闁?
            abiFilters += if (project.hasProperty("includeEmulatorAbi")) {
                listOf("arm64-v8a", "x86_64")
            } else {
                listOf("arm64-v8a")
            }
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                arguments += "-DANDROID_STL=c++_shared"
                cppFlags += "-fopenmp -static-openmp"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    ndkVersion = "27.0.12077973"

    buildTypes {
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            applicationIdSuffix = ".debug"
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // 涓庢寮?绉佷粨鍖呭彲鍏卞瓨鐨勭嫭绔嬫祴璇曞寘锛歛pplicationId=com.yg.comic.test銆乿ersionName 杩藉姞 -test銆?
        create("coexist") {
            initWith(getByName("release"))
            applicationIdSuffix = ".test"
            versionNameSuffix = "-test"
        }
    }

    compileOptions {
        // RC02's public miuix-nav Kotlin DSL inlines JVM 21 bytecode into the app.
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/DEPENDENCIES"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(project(":shared"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.hls)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation(libs.androidx.webkit)
    constraints { implementation(libs.guava.android) }

    implementation(libs.miuix.ui)
    implementation(libs.miuix.preference)
    implementation(libs.miuix.blur)
    implementation(libs.miuix.glass)
    implementation(libs.miuix.nav)
    implementation(libs.material.kolor)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.serialization.json.okio)
    // Mihon/Tachiyomi 闁圭鏅涢惈宥夋焻濮樺磭绠?parentFirstPrefixes(kotlinx./rx.)闁告碍鍨甸鏍ㄧ▔閺勫浚娲ｉ弶鈺傜懁鐞氳鲸绋夐鍕靛晙闁哄啫绻掑▓鎴犵尵娴兼瑧骞?
    // 闁圭鏅涢惈?APK 闁煎浜ｉ棅鈺傜▔瀹ュ棗鈪甸柛鏍ф嫅缁辨繄鈧懓銇樼€靛瞼绱撻崫鍕殤 NoClassDefFoundError闁挎稑娼癮ngamillion 缂?ProtoNumber 閻庡湱鍋炵粊鏉戠暦閳哄绀嗛柕?
    implementation(libs.kotlinx.serialization.protobuf)
    implementation(libs.rx.java)

    // Mihon/Tachiyomi 闁圭鏅涢惈宥嗘交閹邦垼鏀介柣婊庡灠椤ｃ劑鏁嶉崼鐔封挅閻?APK 閺夆晜鍔橀、鎴﹀籍閺堢數璐╅悹褎鐗炵换鏍ㄧ濞戞碍鍩傞悗鍦仜閻ゅ嫰鎮崇敮顔剧濞戞挸绉烽崗姗€鎮介妸褏妞介悹鍥ㄥ灦濠€?stub闁?
    implementation(libs.okhttp)
    // 红果短剧官方匿名接口 SDK（Apache-2.0，https://github.com/beilunyang/openhongguo）
    implementation("io.github.beilunyang:openhongguo:0.4.2")
    implementation(libs.okhttp.brotli)
    // okhttp-zstd 闁告瑯浜欑换姘舵偩?okhttp3.zstd.Zstd 閺夆晜鐟ら柌婊呯尵娴兼瑧绀塎ihon 闁圭鏅涢惈宥夊箰婢跺矁顫﹂柛姘Т缁扁晠鎮介妸銉ф殜闁?
    // 闁圭儤甯″▍?zstd-kmp native闁挎稒顒bzstd-kmp.so 闁革负鍔戦崕鎾礆閸℃瑦鍩傞柡鍫ｆ〃缁变即宕?createJniZstd 闁?abort闁?
    implementation(libs.okhttp.zstd) {
        exclude(group = "com.squareup.zstd")
    }
    implementation(libs.jsoup)
    implementation(libs.androidx.preference)
    implementation(libs.injekt.core)

    implementation(libs.coil.compose)
    implementation(libs.coil.compose.core)
    implementation(libs.coil.network.okhttp)

    implementation(libs.zip4j)
    implementation(libs.junrar)
    implementation(libs.commons.compress)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation("org.json:json:20231013")
}














