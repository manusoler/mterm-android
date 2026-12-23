import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "es.mterm.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "es.mterm.android"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        // Solo los ABI para los que se compila el núcleo (ver cargoBuild): una dependencia trae
        // .so de 32 bits y, sin esto, la APK se instalaba en un móvil armeabi-v7a y fallaba
        // al cargar libmterm_mobile. x86_64 (el emulador) solo en debug: en la release eran 4 MiB,
        // casi la mitad de la APK, que ningún móvil usa. Para probar la release en el emulador:
        // `./gradlew assembleRelease -Pmterm.x86_64=true`.
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        // La clave propia llega solo por el entorno (scripts/publicar.sh), nunca escrita en el
        // proyecto. Sin ella la release se firma con la de depuración, para poder instalarla.
        System.getenv("MTERM_KEYSTORE")?.let { ruta ->
            create("propia") {
                storeFile = file(ruta)
                storePassword = System.getenv("MTERM_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("MTERM_KEY_ALIAS") ?: "mterm"
                keyPassword = System.getenv("MTERM_KEY_PASSWORD") ?: System.getenv("MTERM_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            ndk { abiFilters += "x86_64" }
        }
        release {
            if (project.findProperty("mterm.x86_64") == "true") ndk { abiFilters += "x86_64" }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("propia") ?: signingConfigs.getByName("debug")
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
    }
    packaging {
        jniLibs.useLegacyPackaging = false
    }
    lint {
        // x86_64 queda fuera de la release a propósito (ver abiFilters): la app es para móviles.
        disable += "ChromeOsAbiSupport"
    }
}

// ── El núcleo en Rust: `cargo ndk` deja los .so en src/main/jniLibs ──

val rustRoot = rootProject.projectDir.parentFile
val ndkDir: String? = run {
    val props = Properties()
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { props.load(it) }
    val sdk = props.getProperty("sdk.dir") ?: System.getenv("ANDROID_HOME")
    System.getenv("ANDROID_NDK_HOME") ?: sdk?.let { s -> File(s, "ndk").listFiles()?.maxByOrNull { it.name }?.path }
}

val cargoBuild by tasks.registering(Exec::class) {
    description = "Compila libmterm_mobile.so para arm64-v8a y x86_64 (emulador)"
    workingDir = rustRoot
    ndkDir?.let { environment("ANDROID_NDK_HOME", it) }
    commandLine(
        "cargo", "ndk", "-t", "arm64-v8a", "-t", "x86_64", "-P", "26",
        "-o", file("src/main/jniLibs").path, "build", "-p", "mterm-jni", "--release",
    )
    inputs.dir(File(rustRoot, "crates"))
    // El perfil de compilación (opt-level, LTO) y las versiones también cambian el .so.
    inputs.file(File(rustRoot, "Cargo.toml"))
    inputs.file(File(rustRoot, "Cargo.lock"))
    inputs.dir(File(rustRoot, "../mterm/crates/protocol/src"))
    inputs.dir(File(rustRoot, "../mterm/crates/vt/src"))
    outputs.dir(file("src/main/jniLibs"))
}
tasks.named("preBuild") { dependsOn(cargoBuild) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.04.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250107")
}
