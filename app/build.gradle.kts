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
        versionCode = 346
        versionName = "0.1.346"
        vectorDrawables { useSupportLibrary = true }
        ndk {
            // 閸欐垵绔烽崠鍛涧鐢妇婀￠張?arm64閿涙稒婀伴崷鐗埬侀幏鐔锋珤鐎圭偞绁撮弮鏈电炊 -PincludeEmulatorAbi 閸旂姴娲?x86_64閵?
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
                cFlags += "-fopenmp"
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
        // 与正式/私仓包可共存的独立测试包：applicationId=com.yg.comic.test、versionName 追加 -test。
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
    // Mihon/Tachiyomi 閹碘晛鐫嶉柅姘崇箖 parentFirstPrefixes(kotlinx./rx.)閸氭垵顔栨稉鏄忣洣鏉╂瑤琚辨稉顏勵啀閺冨繒娈戠猾浼欑幢
    // 閹碘晛鐫?APK 閼奉亣闊╂稉宥嗗ⅵ閸栧拑绱濈€瑰じ瀵岀紓鍝勬皑 NoClassDefFoundError閿涘潰angamillion 缂?ProtoNumber 鐎圭偞绁村畷鈺嬬礆閵?
    implementation(libs.kotlinx.serialization.protobuf)
    implementation(libs.rx.java)

    // Mihon/Tachiyomi 閹碘晛鐫嶆潻鎰攽閻滎垰顣ㄩ敍鍫熷⒖鐏?APK 鏉╂劘顢戦弮鏈电贩鐠ф牞绻栨禍娑氭埂鐎圭偛鐤勯悳甯礉娑撳秷鍏橀悽銊х椽鐠囨垶婀?stub閿?
    implementation(libs.okhttp)
    implementation(libs.okhttp.brotli)
    // okhttp-zstd 閸欘亙绻氶悾?okhttp3.zstd.Zstd 鏉╂瑤閲滅猾浼欑礉Mihon 閹碘晛鐫嶉幐澶岃閸氬秴绱╅悽銊ョ暊閿?
    // 閹烘帡娅?zstd-kmp native閿涙ibzstd-kmp.so 閸︺劑鍎撮崚鍡欐埂閺堣桨绱伴崷?createJniZstd 閺?abort閵?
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
}













