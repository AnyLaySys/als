import java.util.zip.*

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

abstract class ExtractTermuxClasses : DefaultTask() {
    @get:InputFiles
    abstract val sourceAar: ConfigurableFileCollection

    @get:OutputFile
    abstract val outputJar: RegularFileProperty

    @TaskAction
    fun extract() {
        ZipFile(sourceAar.singleFile).use { archive ->
            val entry = checkNotNull(archive.getEntry("classes.jar"))
            val output = outputJar.get().asFile
            output.parentFile.mkdirs()
            archive.getInputStream(entry).use { input ->
                output.outputStream().use(input::copyTo)
            }
        }
    }
}

val terminalEmulatorAar = configurations.create("terminalEmulatorAar") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}

val terminalEmulatorClassesDirectory = layout.buildDirectory.dir("generated/termux")
val terminalEmulatorClasses =
    terminalEmulatorClassesDirectory.map { it.file("terminal-emulator.jar") }

val extractTerminalEmulatorClasses =
    tasks.register<ExtractTermuxClasses>("extractTerminalEmulatorClasses") {
        sourceAar.from(terminalEmulatorAar)
        outputJar.set(terminalEmulatorClasses)
    }

android {
    // Package the signed standalone switch in Android nativeLibraryDir.
    packaging.jniLibs.useLegacyPackaging = true
    namespace = "sui.k.als"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }
    buildToolsVersion = "37.0.0"
    ndkVersion = "30.0.15729638"
    defaultConfig {
        applicationId = "sui.k.als"
        minSdk = 35
        targetSdk = 37
        versionCode = 24
        versionName = "26.9.1"
        ndk {
            abiFilters.add("arm64-v8a")
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
        }
    }
    signingConfigs {
        create("local") {
            storeFile = file(System.getenv("ALS_KEYSTORE_FILE")?.takeIf { it.isNotBlank() } ?: "als-local.jks")
            storePassword = System.getenv("ALS_STORE_PASS")?.takeIf { it.isNotBlank() } ?: "als-local-dev-key"
            keyAlias = System.getenv("ALS_KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "als-local"
            keyPassword = System.getenv("ALS_KEY_PASS")?.takeIf { it.isNotBlank() } ?: "als-local-dev-key"
        }
    }
    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("local")
        }
        release {
            signingConfig = signingConfigs.getByName("local")
            isMinifyEnabled = true
            isShrinkResources = true
            setProguardFiles(
                listOf(
                    getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro"
                )
            )
            ndk {
                debugSymbolLevel = "SYMBOL_TABLE"
            }
            packaging {
                resources {
                    excludes += "/META-INF/{AL2.0,LGPL2.1}"
                    excludes += "/META-INF/*.kotlin_module"
                    excludes += "**/DebugProbesKt.bin"
                    excludes += "/META-INF/androidx.*"
                    excludes += "/META-INF/com.android.*"
                    excludes += "/META-INF/kotlin-*"
                    excludes += "/kotlin/**"
                    excludes += "/*.properties"
                    excludes += "/META-INF/*.version"
                    excludes += "/META-INF/*.txt"
                }
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_25
        targetCompatibility = JavaVersion.VERSION_25
    }
    buildFeatures {
        aidl = true
        compose = true
        buildConfig = true
        resValues = false
    }
    bundle {
        language { enableSplit = true }
        density { enableSplit = true }
        abi { enableSplit = true }
    }
}
dependencies {
    implementation(libs.androidx.compose.foundation)
    implementation("androidx.compose.animation:animation")
    implementation("com.composables:composeunstyled-disclosure:2.11.0")
    implementation("sh.calvin.reorderable:reorderable:3.1.0")
    // Use the AndroidX Compose BOM already present in ALS.
    implementation("com.patrykandpatrick.vico:compose-android:3.4.0@aar")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.material)
    implementation(libs.androidx.preference)
    implementation(libs.termux.app) {
        exclude(group = "com.github.termux.termux-app", module = "termux-shared")
        exclude(group = "com.github.termux.termux-app", module = "terminal-emulator")
    }
    terminalEmulatorAar(libs.termux.emulator)
    implementation(files(terminalEmulatorClasses) {
        builtBy(extractTerminalEmulatorClasses)
    })
}