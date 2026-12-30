import java.util.Properties

val localProps = Properties().apply {
    val lpFile = rootProject.file("local.properties")
    if (lpFile.exists()) {
        lpFile.inputStream().use { stream -> this.load(stream) }
    }
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.storm.shijuan"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.storm.shijuan"
        minSdk = 24
        targetSdk = 35
        versionCode = 129
        versionName = "4.50"
        resourceConfigurations += listOf("zh", "zh-rCN")
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        val healthReportUrl = (System.getenv("HEALTH_REPORT_URL")
            ?: project.findProperty("HEALTH_REPORT_URL")?.toString()
            ?: localProps.getProperty("HEALTH_REPORT_URL")
            ?: "").trim().replace("\"", "\\\"")
        val healthReportToken = (System.getenv("HEALTH_REPORT_TOKEN")
            ?: project.findProperty("HEALTH_REPORT_TOKEN")?.toString()
            ?: localProps.getProperty("HEALTH_REPORT_TOKEN")
            ?: "").trim().replace("\"", "\\\"")
        buildConfigField("String", "HEALTH_REPORT_URL", "\"$healthReportUrl\"")
        buildConfigField("String", "HEALTH_REPORT_TOKEN", "\"$healthReportToken\"")
    }

    signingConfigs {
        create("release") {
            val keyPath = System.getenv("KEYSTORE_PATH")
                ?: project.findProperty("KEYSTORE_PATH")?.toString()
                ?: localProps.getProperty("KEYSTORE_PATH")
                ?: "../keystore/shijuan.jks"
            val storePass = System.getenv("KEYSTORE_PASSWORD")
                ?: project.findProperty("KEYSTORE_PASSWORD")?.toString()
                ?: localProps.getProperty("KEYSTORE_PASSWORD")
                ?: (if (file(keyPath).exists()) "shijuan" else null)
            val keyAliasName = System.getenv("KEY_ALIAS")
                ?: project.findProperty("KEY_ALIAS")?.toString()
                ?: localProps.getProperty("KEY_ALIAS")
                ?: "shijuan"
            val keyPass = System.getenv("KEY_PASSWORD")
                ?: project.findProperty("KEY_PASSWORD")?.toString()
                ?: localProps.getProperty("KEY_PASSWORD")
                ?: storePass

            val kFile = file(keyPath)
            if (kFile.exists() && !storePass.isNullOrBlank()) {
                storeFile = kFile
                storePassword = storePass
                keyAlias = keyAliasName
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            val relSigning = signingConfigs.getByName("release")
            if (relSigning.storeFile != null && relSigning.storeFile!!.exists()) {
                signingConfig = relSigning
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            // 使用标准 Android Debug 签名，避免 Debug 与 Release 密钥混用
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "META-INF/DEPENDENCIES",
            "META-INF/androidx/**",
            "org/apache/commons/codec/language/bm/**",
            "DebugProbesKt.bin",
        )
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    val pureBuild = System.getenv("SHIJUAN_PURE_BUILD") == "1" ||
        project.findProperty("pureBuild")?.toString()?.equals("true", ignoreCase = true) == true
    val configuredPrivateDir = (System.getenv("PRIVATE_SOURCES_DIR")
        ?: project.findProperty("PRIVATE_SOURCES_DIR")?.toString()
        ?: localProps.getProperty("PRIVATE_SOURCES_DIR")
        ?: "").trim()
    val privateSourcesDir = if (pureBuild) {
        null
    } else {
        listOfNotNull(
            configuredPrivateDir.takeIf { it.isNotBlank() }?.let { rootProject.file(it) },
            rootProject.file("../slim-sources"),
            rootProject.file("sources-private"),
        ).firstOrNull { it.isDirectory && it.resolve("src/main/kotlin").isDirectory }
    }
    if (privateSourcesDir != null) {
        sourceSets {
            getByName("main") {
                kotlin.srcDir(privateSourcesDir.resolve("src/main/kotlin"))
                val privAssets = privateSourcesDir.resolve("src/main/assets")
                if (privAssets.isDirectory) assets.srcDir(privAssets)
            }
            getByName("test") {
                val privTest = privateSourcesDir.resolve("src/test/kotlin")
                if (privTest.isDirectory) kotlin.srcDir(privTest)
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("top.yukonga.miuix.kmp:miuix-android:0.7.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jsoup:jsoup:1.18.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    val customOrtAar = fileTree("libs") { include("onnxruntime-android-*.aar") }.files.firstOrNull()
    if (customOrtAar != null) {
        implementation(files(customOrtAar))
    } else {
        implementation("com.microsoft.onnxruntime:onnxruntime-android:1.23.0")
    }
    implementation("org.apache.commons:commons-compress:1.26.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.23.0")
    // 单元测试跑在 JVM 上，Android 自带的 org.json 是空壳，这里补一份真实现
    testImplementation("org.json:json:20240303")
}
