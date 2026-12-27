import com.android.build.api.artifact.SingleArtifact
import dev.detekt.gradle.Detekt
import dev.detekt.gradle.DetektCreateBaselineTask
import java.io.StringReader
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
    alias(libs.plugins.detekt)
    alias(libs.plugins.androidx.baselineprofile)
}

val benchmarkBuildTypes = listOf("benchmarkRelease", "nonMinifiedRelease")

android {
    namespace = "fyi.morsel"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "fyi.morsel"
        minSdk = 34
        targetSdk = 37
        versionCode = 4
        versionName = "0.4.0"

        // Ship 64-bit ABIs only (arm64-v8a for devices, x86_64 for emulators/ChromeOS); see specs/device-support.md.
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }

        val useCucumberTests = providers.gradleProperty("cucumberTests").orNull.equals("true", ignoreCase = true)
        val cucumberTags = providers.gradleProperty("cucumberTags").orNull?.takeIf { it.isNotBlank() }
        testInstrumentationRunner = if (useCucumberTests) {
            "io.cucumber.android.runner.CucumberAndroidJUnitRunner"
        } else {
            "androidx.test.runner.AndroidJUnitRunner"
        }
        testInstrumentationRunnerArguments += buildMap {
            put("androidx.compose.ui.test.failure.isScreenshotCaptureEnabled", "true")
            put("androidx.compose.ui.test.failure.isUiHierarchyCaptureEnabled", "true")
            if (useCucumberTests) {
                put("optionsAnnotationPackage", "fyi.morsel.ui.cucumber")
            }
            if (cucumberTags != null) {
                put("tags", cucumberTags)
            }
        }
    }

    val localProperties = Properties().apply {
        val text = providers
            .fileContents(rootProject.layout.projectDirectory.file("local.properties"))
            .asText
            .orNull
        if (text != null) {
            load(StringReader(text))
        }
    }

    fun releaseSigningValue(envName: String, propName: String): String? =
        providers.environmentVariable(envName).orNull?.takeIf { it.isNotBlank() }
            ?: localProperties.getProperty(propName)?.takeIf { it.isNotBlank() }

    val releaseStoreFile = releaseSigningValue("MORSEL_RELEASE_STORE_FILE", "releaseStoreFile")
    val releaseStorePassword = releaseSigningValue("MORSEL_RELEASE_STORE_PASSWORD", "releaseStorePassword")
    val releaseKeyAlias = releaseSigningValue("MORSEL_RELEASE_KEY_ALIAS", "releaseKeyAlias")
    val releaseKeyPassword = releaseSigningValue("MORSEL_RELEASE_KEY_PASSWORD", "releaseKeyPassword")
    val signingValues = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
    val hasReleaseSigning = signingValues.all { it != null }
    if (signingValues.any { it != null } && !hasReleaseSigning) {
        throw GradleException(
            "Incomplete release signing config: set all of releaseStoreFile, releaseStorePassword, " +
                "releaseKeyAlias, and releaseKeyPassword (or matching MORSEL_RELEASE_* env vars)."
        )
    }

    if (hasReleaseSigning) {
        val resolvedStoreFile = file(
            releaseStoreFile!!.replaceFirst(Regex("^~/"), "${System.getProperty("user.home")}/")
        )
        if (!resolvedStoreFile.isFile) {
            throw GradleException("Release keystore not found at ${resolvedStoreFile.absolutePath}")
        }
        signingConfigs {
            create("release") {
                storeFile = resolvedStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            // Lets debug builds install next to a release build without replacing its encrypted data.
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        // The Baseline Profile plugin completes these two. They get an application ID of their own so
        // benchmarks never touch the encrypted data of an installed release build.
        benchmarkBuildTypes.forEach { name ->
            create(name) {
                initWith(getByName("release"))
                applicationIdSuffix = ".benchmark"
                signingConfig = signingConfigs.getByName("debug")
                matchingFallbacks += "release"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        jniLibs {
            // LiteRT's Backend.NPU scans applicationInfo.nativeLibraryDir on disk for vendor dispatch
            // shared libraries (libLiteRtDispatch_*.so), which requires extracting native libs on install.
            useLegacyPackaging = true
        }
    }

    lint {
        warningsAsErrors = true
        abortOnError = true
        disable += setOf(
            "AndroidGradlePluginVersion",
            "GradleDependency",
            "NewerVersionAvailable"
        )
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

detekt {
    // Only the rules enabled in config/detekt.yml run; see that file for what each one guards against.
    buildUponDefaultConfig = false
    config.setFrom(rootProject.layout.projectDirectory.file("config/detekt.yml"))
}

// Workaround for detekt/detekt#9937 (and google/ksp#3328): detekt 2.0.0-alpha.7 dropped the
// compile<Variant>Kotlin dependency under AGP built-in Kotlin, causing Gradle implicit-dependency
// errors against KSP's generated classes directory. Remove once detekt 2.0.0-alpha.8 or KSP > 2.3.15 lands.
tasks.withType<Detekt>().configureEach {
    val variant = name.removePrefix("detekt")
    if (variant.isNotEmpty()) {
        dependsOn(tasks.matching { it.name == "compile${variant}Kotlin" })
    }
}
tasks.withType<DetektCreateBaselineTask>().configureEach {
    val variant = name.removePrefix("detektBaseline")
    if (variant.isNotEmpty()) {
        dependsOn(tasks.matching { it.name == "compile${variant}Kotlin" })
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose-stability.conf"))
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.sqlite.ktx)
    implementation(libs.sqlcipher.android)
    implementation(libs.tink.android)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.exifinterface)
    implementation(libs.coil.compose)
    implementation(libs.litertlm.android) {
        // litert-api pulls Play AI Delivery / Play Services solely for unused AiPackModelProvider;
        // Morsel downloads models directly over HTTPS and keeps zero Google Play Services.
        exclude(group = "com.google.android.play", module = "ai-delivery")
    }
    implementation(libs.litert.npu.runtime.google.tensor)
    implementation(libs.litert.npu.runtime.qualcomm)
    implementation(libs.litert.npu.runtime.mediatek)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.zxing.core)

    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":benchmark"))

    ksp(libs.androidx.room.compiler)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4.accessibility)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.cucumber.android)
    androidTestImplementation(libs.cucumber.picocontainer)
}

abstract class SyncCucumberFeaturesTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val featuresSourceDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun sync() {
        val targetDir = outputDir.dir("features").get().asFile
        targetDir.deleteRecursively()
        targetDir.mkdirs()
        featuresSourceDir.get().asFile
            .walkTopDown()
            .filter { it.isFile && it.extension == "feature" }
            .forEach { file ->
                val rel = file.relativeTo(featuresSourceDir.get().asFile)
                val dest = targetDir.resolve(rel)
                dest.parentFile.mkdirs()
                file.copyTo(dest, overwrite = true)
            }
    }
}

abstract class SyncLegalAssetsTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val privacyPolicyFile: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val termsOfServiceFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun sync() {
        val legalDir = outputDir.dir("legal").get().asFile
        legalDir.mkdirs()
        privacyPolicyFile.get().asFile.copyTo(legalDir.resolve("PRIVACY.md"), overwrite = true)
        termsOfServiceFile.get().asFile.copyTo(legalDir.resolve("TERMS.md"), overwrite = true)
    }
}

abstract class VerifyFileModularityTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val mainKotlinFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val testKotlinFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val stringResourceFiles: ConfigurableFileCollection

    @get:Input
    abstract val maxMainKotlinLines: Property<Int>

    @get:Input
    abstract val maxTestKotlinLines: Property<Int>

    @get:Input
    abstract val maxStringResourceLines: Property<Int>

    @get:Input
    abstract val allowlistedRelativePaths: SetProperty<String>

    @get:Internal
    abstract val androidRootDir: DirectoryProperty

    @TaskAction
    fun verify() {
        val rootPath = androidRootDir.get().asFile.toPath()
        val allowlist = allowlistedRelativePaths.get()
        val violations = mutableListOf<String>()

        fun audit(files: ConfigurableFileCollection, limit: Int, category: String) {
            files.files.sorted().forEach { file ->
                if (!file.isFile) return@forEach
                val relativePath = rootPath.relativize(file.toPath()).toString().replace('\\', '/')
                if (relativePath in allowlist) return@forEach
                val lineCount = file.useLines { it.count() }
                if (lineCount > limit) {
                    violations += "$relativePath: $lineCount lines ($category limit: $limit)"
                }
            }
        }

        audit(mainKotlinFiles, maxMainKotlinLines.get(), "main Kotlin")
        audit(testKotlinFiles, maxTestKotlinLines.get(), "test Kotlin")
        audit(stringResourceFiles, maxStringResourceLines.get(), "string resource")

        if (violations.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine("File modularity check failed (see AGENTS.md for decomposition patterns):")
                    violations.forEach { appendLine("  - $it") }
                }
            )
        }
    }
}

tasks.register<VerifyFileModularityTask>("verifyFileModularity") {
    group = "verification"
    description = "Enforces line-count ceilings on Kotlin source files, test suites, and string resource files."

    mainKotlinFiles.from(fileTree("src/main/java") { include("**/*.kt") })
    testKotlinFiles.from(
        fileTree("src/test/java") { include("**/*.kt") },
        fileTree("src/androidTest/java") { include("**/*.kt") }
    )
    stringResourceFiles.from(fileTree("src/main/res/values") { include("strings*.xml") })

    maxMainKotlinLines.set(900)
    maxTestKotlinLines.set(1000)
    maxStringResourceLines.set(300)
    // Chronological Room migrations stay in one file for linear auditing (see AGENTS.md).
    allowlistedRelativePaths.set(setOf("app/src/main/java/fyi/morsel/data/db/MorselDatabaseMigrations.kt"))
    androidRootDir.set(rootProject.layout.projectDirectory)
}

androidComponents {
    val monorepoRoot = rootProject.layout.projectDirectory.dir("../..")

    onVariants { variant ->
        val taskName = "sync${variant.name.replaceFirstChar { it.uppercase() }}LegalAssets"
        val syncLegalAssets = tasks.register<SyncLegalAssetsTask>(taskName) {
            privacyPolicyFile.set(monorepoRoot.file("PRIVACY.md"))
            termsOfServiceFile.set(monorepoRoot.file("TERMS.md"))
            outputDir.set(layout.buildDirectory.dir("generated/legalAssets/${variant.name}"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(syncLegalAssets, SyncLegalAssetsTask::outputDir)

        variant.androidTest?.let { androidTest ->
            val syncFeaturesTaskName = "sync${variant.name.replaceFirstChar { it.uppercase() }}CucumberFeatures"
            val syncFeatures = tasks.register<SyncCucumberFeaturesTask>(syncFeaturesTaskName) {
                featuresSourceDir.set(monorepoRoot.dir("features"))
                outputDir.set(layout.buildDirectory.dir("generated/cucumberFeatures/${variant.name}"))
            }
            androidTest.sources.assets?.addGeneratedSourceDirectory(syncFeatures, SyncCucumberFeaturesTask::outputDir)
        }
    }

    // Synthetic log data for benchmarks, which must never be part of a release build. The Baseline Profile
    // plugin replaces manifests that are set in `sourceSets`, so they are added per variant.
    benchmarkBuildTypes.forEach { name ->
        onVariants(selector().withBuildType(name)) { variant ->
            variant.sources.kotlin?.addStaticSourceDirectory("src/benchmark/java")
            variant.sources.manifests.addStaticManifestFile("src/benchmark/AndroidManifest.xml")
        }
    }

    onVariants(selector().withBuildType("release")) { variant ->
        tasks.register("verifyReleaseManifestPrivacy") {
            group = "verification"
            description = "Audits the merged release AndroidManifest and data extraction rules for privacy invariants."

            // The public artifact API both locates the merged manifest and wires the task dependency,
            // instead of reading AGP's internal intermediates path.
            val manifestFile = variant.artifacts.get(SingleArtifact.MERGED_MANIFEST)
            val dataExtractionRulesFile = layout.projectDirectory.file("src/main/res/xml/data_extraction_rules.xml")
            val networkSecurityConfigFile =
                layout.projectDirectory.file("src/main/res/xml/network_security_config.xml")

            inputs.file(manifestFile)
            inputs.file(dataExtractionRulesFile)
            inputs.file(networkSecurityConfigFile)

            doLast {
                val allowedPermissions = setOf(
                    "android.permission.CAMERA",
                    // User-initiated OpenStreetMap lookups only; HTTPS is enforced below.
                    "android.permission.INTERNET",
                    // One-shot foreground fixes; ACCESS_BACKGROUND_LOCATION stays forbidden by omission.
                    "android.permission.ACCESS_COARSE_LOCATION",
                    "android.permission.ACCESS_FINE_LOCATION",
                    // Opt-in local meal reminders; USE_EXACT_ALARM remains forbidden by omission.
                    "android.permission.POST_NOTIFICATIONS",
                    "android.permission.RECEIVE_BOOT_COMPLETED",
                    "android.permission.SCHEDULE_EXACT_ALARM",
                    // Wi-Fi-only metered check before multi-GB Gemma model downloads and sync photo transfers.
                    "android.permission.ACCESS_NETWORK_STATE",
                    // WorkManager-only wake lock for opportunistic background sync; Morsel never acquires wake locks directly.
                    "android.permission.WAKE_LOCK",
                    "fyi.morsel.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
                )
                val androidNs = "http://schemas.android.com/apk/res/android"
                val parser = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }

                val manifestDoc = parser.newDocumentBuilder().parse(manifestFile.get().asFile)
                val permissionNodes = manifestDoc.getElementsByTagName("uses-permission")
                val foundPermissions = mutableSetOf<String>()
                for (i in 0 until permissionNodes.length) {
                    val element = permissionNodes.item(i) as Element
                    val name = element.getAttributeNS(androidNs, "name")
                    foundPermissions.add(name)
                }
                val unexpectedPermissions = foundPermissions - allowedPermissions
                if (unexpectedPermissions.isNotEmpty()) {
                    throw GradleException(
                        "Privacy audit failed: unexpected permissions in release manifest: $unexpectedPermissions"
                    )
                }

                // Morsel never runs foreground services; WorkManager's SystemForegroundService and any
                // foregroundServiceType declaration must stay absent from the release manifest.
                val serviceNodes = manifestDoc.getElementsByTagName("service")
                for (i in 0 until serviceNodes.length) {
                    val service = serviceNodes.item(i) as Element
                    val serviceName = service.getAttributeNS(androidNs, "name")
                    if (serviceName == "androidx.work.impl.foreground.SystemForegroundService") {
                        throw GradleException(
                            "Privacy audit failed: WorkManager SystemForegroundService must be removed"
                        )
                    }
                    if (service.hasAttributeNS(androidNs, "foregroundServiceType")) {
                        throw GradleException(
                            "Privacy audit failed: service $serviceName must not declare foregroundServiceType"
                        )
                    }
                }

                // Release builds must stay free of Google Play Services / Play Core manifest entries.
                val forbiddenPlayPrefixes = listOf("com.google.android.gms.", "com.google.android.play.")
                for (tag in listOf("activity", "service", "receiver", "provider", "meta-data")) {
                    val nodes = manifestDoc.getElementsByTagName(tag)
                    for (i in 0 until nodes.length) {
                        val element = nodes.item(i) as Element
                        val name = element.getAttributeNS(androidNs, "name")
                        if (forbiddenPlayPrefixes.any { name.startsWith(it) }) {
                            throw GradleException(
                                "Privacy audit failed: unexpected Play Services/Core <$tag> in release manifest: $name"
                            )
                        }
                    }
                }

                val appElement = manifestDoc.getElementsByTagName("application").item(0) as Element
                if (appElement.getAttributeNS(androidNs, "allowBackup") != "false") {
                    throw GradleException("Privacy audit failed: android:allowBackup must be false")
                }
                if (appElement.getAttributeNS(androidNs, "debuggable") == "true") {
                    throw GradleException("Privacy audit failed: release manifest must not be debuggable")
                }
                if (appElement.getAttributeNS(androidNs, "dataExtractionRules") != "@xml/data_extraction_rules") {
                    throw GradleException("Privacy audit failed: android:dataExtractionRules must be set")
                }
                if (appElement.getAttributeNS(androidNs, "usesCleartextTraffic") == "true") {
                    throw GradleException("Privacy audit failed: android:usesCleartextTraffic must not be true")
                }
                if (appElement.getAttributeNS(androidNs, "networkSecurityConfig") != "@xml/network_security_config") {
                    throw GradleException("Privacy audit failed: android:networkSecurityConfig must be set")
                }
                if (appElement.getAttributeNS(androidNs, "supportsRtl") != "true") {
                    throw GradleException("Device support audit failed: android:supportsRtl must be true")
                }
                if (appElement.getAttributeNS(androidNs, "enableOnBackInvokedCallback") != "true") {
                    throw GradleException(
                        "Device support audit failed: android:enableOnBackInvokedCallback must be true"
                    )
                }

                // Every merged <uses-feature> must be optional so tablets and cameraless devices aren't excluded.
                val featureNodes = manifestDoc.getElementsByTagName("uses-feature")
                for (i in 0 until featureNodes.length) {
                    val feature = featureNodes.item(i) as Element
                    val featureName = feature.getAttributeNS(androidNs, "name")
                    val required = feature.getAttributeNS(androidNs, "required")
                    if (required != "false") {
                        throw GradleException(
                            "Device support audit failed: <uses-feature android:name=\"$featureName\"> must set " +
                                "android:required=\"false\""
                        )
                    }
                }

                // Activities must stay resizable and unlocked across foldables, tablets, and desktop windows.
                val activityNodes = manifestDoc.getElementsByTagName("activity")
                for (i in 0 until activityNodes.length) {
                    val activity = activityNodes.item(i) as Element
                    val activityName = activity.getAttributeNS(androidNs, "name")
                    if (activity.hasAttributeNS(androidNs, "screenOrientation")) {
                        throw GradleException(
                            "Device support audit failed: activity $activityName must not lock screenOrientation"
                        )
                    }
                    if (activity.getAttributeNS(androidNs, "resizeableActivity") == "false") {
                        throw GradleException(
                            "Device support audit failed: activity $activityName must remain resizeable"
                        )
                    }
                    if (activityName.startsWith("fyi.morsel.benchmark.")) {
                        throw GradleException("Privacy audit failed: benchmark-only activity $activityName in release")
                    }
                }

                val networkDoc = parser.newDocumentBuilder().parse(networkSecurityConfigFile.asFile)
                val baseConfig = networkDoc.getElementsByTagName("base-config").item(0) as? Element
                if (baseConfig?.getAttribute("cleartextTrafficPermitted") != "false") {
                    throw GradleException(
                        "Privacy audit failed: network_security_config base-config must set " +
                            "cleartextTrafficPermitted=\"false\""
                    )
                }
                for (tag in listOf("domain-config", "debug-overrides")) {
                    val nodes = networkDoc.getElementsByTagName(tag)
                    if (nodes.length > 0) {
                        throw GradleException("Privacy audit failed: network_security_config must not use <$tag>")
                    }
                }
                val certificates = networkDoc.getElementsByTagName("certificates")
                for (i in 0 until certificates.length) {
                    if ((certificates.item(i) as Element).getAttribute("src") != "system") {
                        throw GradleException("Privacy audit failed: network_security_config may only trust system CAs")
                    }
                }

                val requiredExcludedDomains = setOf("root", "file", "database", "sharedpref", "external")
                val extractionDoc = parser.newDocumentBuilder().parse(dataExtractionRulesFile.asFile)
                for (section in listOf("cloud-backup", "device-transfer")) {
                    val sectionNode = extractionDoc.getElementsByTagName(section).item(0) as? Element
                        ?: throw GradleException(
                            "Privacy audit failed: missing <$section> in data_extraction_rules.xml"
                        )
                    val excludes = sectionNode.getElementsByTagName("exclude")
                    val excludedDomains = (0 until excludes.length)
                        .map { (excludes.item(it) as Element).getAttribute("domain") }
                        .toSet()
                    if (!excludedDomains.containsAll(requiredExcludedDomains)) {
                        throw GradleException(
                            "Privacy audit failed: <$section> missing excluded domains: " +
                                "${requiredExcludedDomains - excludedDomains}"
                        )
                    }
                }
            }
        }
    }
}
