import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Подпись release из keystore.properties (вне git). Нет файла - подпись через IDE.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}

android {
    namespace = "com.freeturn.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.freeturn.app"
        // gomobile собирает ядро с -androidapi 24.
        minSdk = 24
        targetSdk = 37
        versionName = "6.0.0-mvp.1"
        versionCode = 60000
    }

    splits {
        abi {
            isEnable = true
            reset()
            if (providers.gradleProperty("freeturnEmulator").orNull == "true") {
                include("x86_64")
            } else {
                include("arm64-v8a", "armeabi-v7a")
            }
            isUniversalApk = false
        }
    }

    packaging {
        resources.excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
    }

    buildFeatures {
        compose = true
        resValues = true
        buildConfig = true
    }

    signingConfigs {
        // Стабильный dev-ключ из репозитория. Нужен, чтобы сборки из разных
        // запусков CI (и локальные) имели одну подпись и обновляли друг друга:
        // android не ставит APK поверх приложения с другой подписью.
        create("dev") {
            storeFile = rootProject.file("dev-keystore.jks")
            storePassword = "freeturn"
            keyAlias = "freeturn"
            keyPassword = "freeturn"
        }
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            resValue("string", "app_name", "FreeTurn Debug")
            signingConfig = signingConfigs.getByName("dev")
        }
        release {
            resValue("string", "app_name", "FreeTurn")
            // Без keystore.properties остаётся стабильная dev-подпись, а не unsigned APK.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("dev")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // SshRepository использует java.time, поэтому нужен desugaring.
        isCoreLibraryDesugaringEnabled = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

composeCompiler {
    if (project.findProperty("composeReports") == "true") {
        reportsDestination = layout.buildDirectory.dir("compose_reports")
        metricsDestination = layout.buildDirectory.dir("compose_metrics")
    }
}

dependencies {
    // Ядро + gomobile-биндинг; файл кладёт fetchFreeturnAar
    implementation(files(layout.projectDirectory.file("libs/freeturn.aar")))

    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.webkit)
    implementation(libs.jsch)
    implementation(libs.bouncycastle)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.adaptive.nav.suite)

    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.koin.androidx.compose)
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.mlkit.barcode.scanning)
    implementation(libs.zxing.core)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.kotlinxCoroutinesTest)
    testImplementation(libs.koin.test)
}

/** Loads a matching native archive and server RPC installer. */
abstract class FetchFreeturnAar : DefaultTask() {
    @get:Input
    abstract val repo: Property<String>

    /** Конкретный тег релиза или локальный AAR. */
    @get:Input
    abstract val version: Property<String>

    @get:Input
    @get:Optional
    abstract val checksum: Property<String>

    @get:Internal
    abstract val token: Property<String>

    /** Вне build/ - переживает clean, общий на все проекты. */
    @get:Internal
    abstract val cacheDir: DirectoryProperty

    @get:OutputFile
    abstract val aarFile: RegularFileProperty

    @get:OutputFile
    abstract val scriptFile: RegularFileProperty

    @get:OutputDirectory
    abstract val installerAssets: DirectoryProperty

    @TaskAction
    fun fetch() {
        val aar = aarFile.get().asFile
        val script = scriptFile.get().asFile
        val requested = version.get().trim()
        if (requested.equals("local", ignoreCase = true)) {
            val sums = File(aar.parentFile, "checksums.txt")
            verify(aar, checksum.orNull ?: readChecksum(sums, aar.name))
            verify(script, readChecksum(sums, script.name))
        } else {
            require(requested.matches(Regex("v?[0-9][0-9A-Za-z._-]*"))) {
                "Use a specific FreeTurn release tag or local"
            }
            val tag = if (requested.startsWith("v")) requested else "v$requested"
            val repository = repo.get()
            require(repository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")))
            val base = "https://github.com/$repository/releases/download/$tag"
            val cache = File(cacheDir.get().asFile, "$repository/$tag").apply { mkdirs() }
            val sums = cachedFile(File(cache, "checksums.txt"), "$base/checksums.txt")
            fetchVerified(aar, cache, base, checksum.orNull ?: readChecksum(sums, aar.name))
            fetchVerified(script, cache, base, readChecksum(sums, script.name))
            logger.lifecycle("FreeTurn artifacts $repository@$tag verified")
        }
        script.copyTo(installerAssets.file(script.name).get().asFile, overwrite = true)
    }

    private fun fetchVerified(file: File, cache: File, base: String, expected: String) {
        if (file.isFile && sha256(file).equals(expected, ignoreCase = true)) return
        val cached = File(cache, file.name)
        if (cached.isFile && !sha256(cached).equals(expected, ignoreCase = true)) cached.delete()
        val src = cachedFile(cached, "$base/${file.name}")
        verify(src, expected)
        src.copyTo(file, overwrite = true)
    }

    private fun readChecksum(file: File, asset: String): String {
        if (!file.isFile) throw GradleException("FreeTurn checksum file missing: ${file.path}")
        return file.useLines { lines ->
            lines.map { it.trim().split(Regex("\\s+")) }
                .firstOrNull { it.size == 2 && it[1].removePrefix("*") == asset }
                ?.first()
        } ?: throw GradleException("FreeTurn checksum missing for $asset")
    }

    private fun verify(file: File, expected: String) {
        if (!file.isFile) throw GradleException("FreeTurn artifact missing: ${file.path}")
        if (!expected.matches(Regex("[0-9a-fA-F]{64}")) || !sha256(file).equals(expected, ignoreCase = true)) {
            throw GradleException("FreeTurn SHA-256 mismatch: ${file.path}")
        }
    }

    private fun cachedFile(dest: File, url: String): File {
        if (dest.isFile && dest.length() > 0) return dest
        val tmp = File(dest.parentFile, "${dest.name}.part")
        tmp.writeBytes(httpGet(url, "application/octet-stream"))
        tmp.renameTo(dest)
        return dest
    }

    private fun httpGet(url: String, accept: String): ByteArray {
        var current = URI(url).toURL()
        repeat(6) {
            val conn = (current.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 30_000
                readTimeout = 300_000
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", "freeturn-android-build")
                // Токен только на github.com - на редиректе в CDN он ломает подписанный URL
                val t = token.orNull
                if (!t.isNullOrBlank() && current.host == "github.com") {
                    setRequestProperty("Authorization", "Bearer $t")
                }
            }
            try {
                when (val code = conn.responseCode) {
                    in 200..299 -> return conn.inputStream.use { it.readBytes() }
                    301, 302, 303, 307, 308 -> {
                        val loc = conn.getHeaderField("Location")
                            ?: throw GradleException("редирект без Location на $current")
                        current = current.toURI().resolve(loc).toURL()
                        if (current.protocol != "https") throw GradleException("FreeTurn AAR redirect must use HTTPS")
                    }
                    else -> throw GradleException("FreeTurn AAR HTTP $code from ${current.host}")
                }
            } finally {
                conn.disconnect()
            }
        }
        throw GradleException("слишком много редиректов на $url")
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

}

val fetchFreeturnAar = tasks.register<FetchFreeturnAar>("fetchFreeturnAar") {
    description = "Качает freeturn.aar из релизов free-turn-proxy в app/libs"
    group = "build"
    repo.set(providers.gradleProperty("freeturnAarRepo").orElse("purkalolka/free-turn-proxy"))
    version.set(
        providers.gradleProperty("freeturnAar")
            .orElse(providers.environmentVariable("FREETURN_AAR_VERSION"))
            .orElse("v5.1.0-p1")
    )
    checksum.set(providers.gradleProperty("freeturnAarSha256").orElse(providers.environmentVariable("FREETURN_AAR_SHA256")))
    token.set(providers.environmentVariable("GITHUB_TOKEN"))
    cacheDir.set(layout.dir(provider { File(gradle.gradleUserHomeDir, "caches/freeturn-core") }))
    aarFile.set(layout.projectDirectory.file("libs/freeturn.aar"))
    scriptFile.set(layout.projectDirectory.file("libs/install.sh"))
    installerAssets.set(layout.buildDirectory.dir("generated/freeturn-installer"))
    // Verify a local or cached artifact on every build.
    outputs.upToDateWhen { false }
}

// AAR нужен на компиляции, а не на упаковке - качаем в любой сборке.
// matching, а не named - таски вариантов AGP создаёт позже конфигурации скрипта.
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(fetchFreeturnAar) }

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(fetchFreeturnAar, FetchFreeturnAar::installerAssets)
    }
}
