import java.text.SimpleDateFormat
import java.util.Date
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

val buildInstant = Date()
val buildTime: String = SimpleDateFormat("yyyy-MM-dd HH:mm").format(buildInstant)
val buildStamp: String = SimpleDateFormat("MMdd.HHmm").format(buildInstant)
val sourceRevision: String = runCatching {
    providers.exec {
        workingDir(rootProject.projectDir)
        commandLine("git", "rev-parse", "--short=8", "HEAD")
    }.standardOutput.asText.get().trim().ifEmpty { "unknown" }
}.getOrDefault("unknown")
val isWorkingTreeDirty: Boolean = runCatching {
    providers.exec {
        workingDir(rootProject.projectDir)
        commandLine("git", "status", "--porcelain")
    }.standardOutput.asText.get().trim().isNotEmpty()
}.getOrDefault(false)

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.isFile) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}
val releaseStorePath = providers.environmentVariable("ANDROID_KEYSTORE_PATH").orNull
    ?: keystoreProps.getProperty("storeFile")?.takeIf { it.isNotBlank() }
val releaseStorePassword = providers.environmentVariable("KEYSTORE_PASSWORD").orNull
    ?: keystoreProps.getProperty("storePassword")?.takeIf { it.isNotBlank() }
val releaseKeyAlias = providers.environmentVariable("KEY_ALIAS").orNull
    ?: keystoreProps.getProperty("keyAlias")?.takeIf { it.isNotBlank() }
val releaseKeyPassword = providers.environmentVariable("KEY_PASSWORD").orNull
    ?: keystoreProps.getProperty("keyPassword")?.takeIf { it.isNotBlank() }
val hasReleaseKeystore = !releaseStorePath.isNullOrBlank() &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank() &&
    file(releaseStorePath).isFile

val miuixVersion = "0.9.5-rc08"

android {
    namespace = "dev.count.ledger"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        applicationId = "dev.count.ledger"
        minSdk = 30
        targetSdk = 36
        versionCode = 52
        versionName = "0.10.12-schema16"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "MIUIX_VERSION", "\"$miuixVersion\"")
        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
        buildConfigField("String", "SOURCE_REVISION", "\"$sourceRevision\"")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file(".gradle/debug.keystore")
        }
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = file(releaseStorePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug.$buildStamp"
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            if (isWorkingTreeDirty) {
                versionNameSuffix = "-dev.$buildStamp"
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}
androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    // Old empty databases are migration fixtures. Keep the current seed and every upgrade script.
    variant.androidResources.ignoreAssetsPatterns.addAll((1..15).map { "p$it.db" } + "p1.sql")
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21) } }
ksp { arg("room.schemaLocation", "$projectDir/schemas") }

// Keep the development key inside this checkout, where sandboxed builds can create it.
val prepareDebugKey = tasks.register<Exec>("prepareDebugKey") {
    val key = rootProject.file(".gradle/debug.keystore")
    outputs.file(key)
    onlyIf { !key.exists() }
    doFirst { key.parentFile.mkdirs() }
    commandLine("${System.getProperty("java.home")}/bin/keytool", "-genkeypair", "-keystore", key,
        "-storepass", "android", "-alias", "androiddebugkey", "-keypass", "android", "-keyalg", "RSA",
        "-keysize", "2048", "-validity", "10000", "-dname", "CN=Android Debug,O=Android,C=US")
}
tasks.matching {
    it.name == "validateSigningDebug" || it.name == "validateSigningDebugAndroidTest" ||
        (it.name == "validateSigningRelease" && !hasReleaseKeystore)
}.configureEach { dependsOn(prepareDebugKey) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("top.yukonga.miuix.kmp:miuix-ui-android:$miuixVersion")
    implementation("top.yukonga.miuix.kmp:miuix-glass-android:$miuixVersion")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:$miuixVersion")
    implementation("top.yukonga.miuix.kmp:miuix-icons-symbol-android:$miuixVersion")
    implementation("top.yukonga.miuix.kmp:miuix-nav-android:$miuixVersion")
    // Already shipped by miuix-nav at runtime. Parse data-only chart blocks without a WebView.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    // WebDAV backup transport (supports PROPFIND / MKCOL / PUT / GET / DELETE and streaming).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.work:work-runtime:2.11.2")
    implementation("androidx.room:room-runtime:2.8.4")
    implementation("androidx.room:room-ktx:2.8.4")
    ksp("androidx.room:room-compiler:2.8.4")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
