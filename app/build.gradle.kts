import java.io.File
import java.util.Properties
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystoreProperties = Properties()
val keystorePropertiesFile = rootProject.file("keystore.properties")
if (keystorePropertiesFile.exists()) {
    keystorePropertiesFile.inputStream().use { keystoreProperties.load(it) }
}

val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localPropertiesFile.inputStream().use { localProperties.load(it) }
}
// Токен синхронизации читается из local.properties (не в репозитории) и
// встраивается в сборку только в обфусцированном виде (см. generateEmbeddedToken).
val embeddedGithubToken = localProperties.getProperty("github.token", "").trim()
val supabaseUrl = localProperties.getProperty("SUPABASE_URL", "").trim()
val supabasePublishableKey = localProperties.getProperty("SUPABASE_PUBLISHABLE_KEY", "").trim()
    .ifBlank { localProperties.getProperty("SUPABASE_ANON_KEY", "").trim() }

val embeddedTokenDir = layout.buildDirectory.dir("generated/source/embeddedToken")

val generateEmbeddedToken by tasks.registering {
    val token = embeddedGithubToken
    val outputDir = embeddedTokenDir
    inputs.property("tokenFingerprint", token.hashCode())
    outputs.dir(outputDir)
    doLast {
        val dir = outputDir.get().asFile.resolve("com/onlinechallenges/app/data")
        dir.mkdirs()
        val target = File(dir, "EmbeddedTokenData.kt")
        if (token.isBlank()) {
            target.writeText(
                """
                package com.onlinechallenges.app.data

                internal object EmbeddedTokenData {
                    val parts: Array<IntArray> = emptyArray()
                }
                """.trimIndent() + "\n"
            )
            return@doLast
        }
        val random = SecureRandom()
        val key = ByteArray(32).also { random.nextBytes(it) }
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        val ciphertext = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        val payload = key + nonce + ciphertext
        val mixed = IntArray(payload.size) { index ->
            (payload[index].toInt() and 0xff) xor ((0x5A + index * 31) and 0xff)
        }
        val parts = arrayOf(0, 1, 2).map { residue ->
            mixed.filterIndexed { index, _ -> index % 3 == residue }.toIntArray()
        }
        fun literal(values: IntArray) = values.joinToString(", ")
        target.writeText(
            "package com.onlinechallenges.app.data\n\n" +
                "internal object EmbeddedTokenData {\n" +
                "    val parts: Array<IntArray> = arrayOf(\n" +
                parts.joinToString(",\n") { "        intArrayOf(${literal(it)})" } +
                "\n    )\n" +
                "}\n"
        )
    }
}

tasks.named("preBuild") {
    dependsOn(generateEmbeddedToken)
}

android {
    namespace = "com.onlinechallenges.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.onlinechallenges.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 34
        versionName = "1.6.20.1"
        buildConfigField("String", "SUPABASE_URL", "\"$supabaseUrl\"")
        buildConfigField("String", "SUPABASE_PUBLISHABLE_KEY", "\"$supabasePublishableKey\"")
        resourceConfigurations += listOf("ru")
    }

    sourceSets.getByName("main").java.srcDir(embeddedTokenDir)

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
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
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    val supabaseVersion = "3.0.3"
    implementation("io.github.jan-tennert.supabase:auth-kt:$supabaseVersion")
    implementation("io.ktor:ktor-client-okhttp:3.0.2")
    implementation("androidx.health.connect:connect-client:1.1.0-alpha12")
    implementation("androidx.media3:media3-transformer:1.5.1")
    implementation("androidx.media3:media3-effect:1.5.1")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
}
