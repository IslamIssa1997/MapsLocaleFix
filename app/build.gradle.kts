import java.util.Base64

plugins {
    alias(libs.plugins.agp.app)
}

val envKeystoreB64:     String? = System.getenv("SIGNING_KEYSTORE_BASE64")
val envStorePassword:   String? = System.getenv("SIGNING_STORE_PASSWORD")
val envKeyAlias:        String? = System.getenv("SIGNING_KEY_ALIAS")
val envKeyPassword:     String? = System.getenv("SIGNING_KEY_PASSWORD")

val resolvedKeystore: File? = envKeystoreB64?.takeIf { it.isNotBlank() }?.let { b64 ->
    val out = layout.buildDirectory.file("signing/release.keystore").get().asFile
    out.parentFile.mkdirs()
    out.writeBytes(Base64.getDecoder().decode(b64.replace("\\s".toRegex(), "")))
    out
} ?: rootProject.file("release.keystore").takeIf { it.exists() }

android {
    namespace = "io.github.islam.mapslocalefix"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "io.github.islam.mapslocalefix"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        if (resolvedKeystore != null) {
            create("release") {
                storeFile     = resolvedKeystore
                storePassword = envStorePassword
                keyAlias      = envKeyAlias
                keyPassword   = envKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs["debug"]
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    packaging {
        resources {
            merges += "META-INF/xposed/*"
            excludes += "**"
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    compileOnly(libs.libxposed.api)
    implementation("androidx.annotation:annotation:1.9.1")
}
