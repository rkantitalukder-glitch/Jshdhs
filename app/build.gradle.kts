import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy
import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

abstract class GenerateCertGuardTask : DefaultTask() {
  @get:InputFile
  @get:Optional
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val keystoreFile: RegularFileProperty

  @get:InputFile
  @get:Optional
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val fallbackBase64File: RegularFileProperty

  @get:Input
  @get:Optional
  abstract val storePasswordValue: Property<String>

  @get:Input
  abstract val keyAliasValue: Property<String>

  @get:OutputDirectory
  abstract val outputDir: DirectoryProperty

  @TaskAction
  fun generate() {
    val ksFile = keystoreFile.orNull?.asFile?.takeIf { it.exists() && it.length() > 0L }
    val b64File = fallbackBase64File.orNull?.asFile?.takeIf { it.exists() && it.length() > 0L }
    val password = storePasswordValue.orNull?.toCharArray()
    val alias = keyAliasValue.get()

    val sha256Hex = when {
      ksFile != null -> extractCertSha256(ksFile.readBytes(), password, alias)
      b64File != null -> {
        val cleaned = b64File.readText(Charsets.UTF_8).replace(Regex("\\s+"), "")
        var raw = Base64.getDecoder().decode(cleaned)
        if (raw.size >= 3 && raw[0] == 'M'.code.toByte() && raw[1] == 'I'.code.toByte() && raw[2] == 'I'.code.toByte()) {
          raw = Base64.getDecoder().decode(raw)
        }
        extractCertSha256(raw, password, alias)
      }
      else -> error("No signing keystore available to compute BuildCertDigest")
    }

    val key = byteArrayOf(
      0x7A.toByte(), 0x3D.toByte(), 0x91.toByte(),
      0xC4.toByte(), 0x2F.toByte(), 0x58.toByte()
    )
    val plain = sha256Hex.lowercase(Locale.US).toByteArray(Charsets.UTF_8)
    val encoded = ByteArray(plain.size) { i ->
      val p = plain[i].toInt() and 0xFF
      val k = key[i % key.size].toInt() and 0xFF
      val salt = (i * 19 + 7) and 0xFF
      (p xor k xor salt).toByte()
    }

    fun formatBytes(bytes: ByteArray): String =
      bytes.joinToString(", ") { b -> "0x%02X.toByte()".format(b.toInt() and 0xFF) }

    val outFile = outputDir.get().file("com/example/security/BuildCertDigest.kt").asFile
    outFile.parentFile.mkdirs()
    outFile.writeText(
      """
      package com.example.security

      internal object BuildCertDigest {
          private val K = byteArrayOf(${formatBytes(key)})
          private val D = byteArrayOf(${formatBytes(encoded)})

          fun expectedSha256(): String = HostSegmentCodec.withDecodedString(D, K) { it }
      }
      """.trimIndent() + "\n",
      Charsets.UTF_8
    )
  }

  private fun extractCertSha256(keystoreBytes: ByteArray, password: CharArray?, alias: String): String {
    val types = listOf("PKCS12", KeyStore.getDefaultType(), "JKS").distinct()
    var loaded: KeyStore? = null
    for (type in types) {
      val attempt = runCatching {
        KeyStore.getInstance(type).apply {
          ByteArrayInputStream(keystoreBytes).use { load(it, password) }
        }
      }.getOrNull()
      if (attempt != null) {
        loaded = attempt
        break
      }
    }
    val ks = loaded ?: error("Unable to load signing keystore")
    val cert = ks.getCertificate(alias)
      ?: ks.aliases().toList().firstOrNull()?.let { ks.getCertificate(it) }
      ?: error("No signing certificate found in keystore for alias '$alias'")
    val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
    return digest.joinToString("") { "%02x".format(it) }
  }
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.autotask.gzgvpf"
    minSdk = 24
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    ndk {
      abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
    }
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = true
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
  packaging {
    jniLibs {
      useLegacyPackaging = false
    }
    resources {
      excludes += listOf(
        "/META-INF/{AL2.0,LGPL2.1}",
        "META-INF/*.kotlin_module",
        "META-INF/versions/**",
        "DebugProbesKt.bin"
      )
    }
  }
  androidResources {
    localeFilters += "en"
    noCompress += listOf("onnx", "ort", "tflite")
  }
}

androidComponents {
  onVariants { variant ->
    val isRelease = variant.name.contains("release", ignoreCase = true)
    val signingName = if (isRelease) "release" else "debugConfig"
    val signingCfg = android.signingConfigs.getByName(signingName)
    val ksPath = signingCfg.storeFile
    val fallbackB64 = rootProject.layout.projectDirectory.file("debug.keystore.base64").asFile
    val taskCap = variant.name.replaceFirstChar { it.uppercaseChar() }

    val certTask = tasks.register<GenerateCertGuardTask>("generate${taskCap}CertGuard") {
      if (ksPath != null) {
        keystoreFile.set(providers.provider {
          ksPath.takeIf { it.exists() }?.let { rootProject.layout.projectDirectory.file(it.absolutePath) }
        })
      }
      if (!isRelease) {
        fallbackBase64File.set(providers.provider {
          fallbackB64.takeIf { it.exists() }?.let { rootProject.layout.projectDirectory.file(it.absolutePath) }
        })
      }
      storePasswordValue.set(signingCfg.storePassword)
      keyAliasValue.set(signingCfg.keyAlias ?: if (isRelease) "upload" else "androiddebugkey")
    }
    variant.sources.kotlin?.addGeneratedSourceDirectory(certTask, GenerateCertGuardTask::outputDir)
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  // implementation(libs.androidx.compose.material.icons.core)
  // implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.webkit)
  // implementation(libs.androidx.room.ktx)
  // implementation(libs.androidx.room.runtime)
  // implementation(libs.coil.compose)
  // implementation(libs.converter.moshi)
  // implementation(libs.firebase.ai)
  implementation(libs.firebase.firestore)

  implementation(libs.firebase.auth)
  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services)
  implementation(libs.googleid)
  // implementation(libs.firebase.appcheck.recaptcha)
  // implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  // implementation(libs.logging.interceptor)
  // implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  // implementation(libs.retrofit)
  // implementation(libs.onnxruntime.android)
  // implementation(libs.mlkit.text.recognition)
  // implementation(libs.mlkit.image.labeling)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  // "ksp"(libs.androidx.room.compiler)
  // "ksp"(libs.moshi.kotlin.codegen)
}
