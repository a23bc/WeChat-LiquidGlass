import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    id("com.android.application") version "9.4.1"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
}

// Glasmio is pinned to its latest published release tag; never float this.
// https://github.com/NEORUAA/Glasmio/releases (v0.1.7, Maven Central)
val glasmioVersion = "0.1.7"
val moduleVersion = "0.3.0"

android {
    namespace = "io.github.a23bc.liquidglass"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "io.github.a23bc.liquidglass"
        // Glasmio requires Android 12+; the module used to reach down to 26.
        minSdk = 31
        targetSdk = 37
        versionCode = 7
        versionName = moduleVersion
    }

    buildFeatures { compose = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildTypes {
        release {
            // The module APK ships minified with the 49-name SFCompose subset
            // (scratch/subset_sfcompose.py) under assets/glasmio/sfcompose so the
            // standalone UI draws real SF glyphs through Glasmio's store channel.
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    lint {
        abortOnError = false
    }

    testOptions {
        // r38 unit tests (src/test): ViewGeom's tree-walking helpers are
        // exercised against inert fake android.view.View subclasses; the
        // platform stubs must return default values instead of throwing
        // "Stub!". No Robolectric, no framework mocking.
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.neoruaa.glasmio:glasmio-glass:$glasmioVersion")
    // The standalone control surface reuses the library's own controls
    // (GlasmioCard / GlasmioSlider); same pinned version, never float.
    implementation("io.github.neoruaa.glasmio:glasmio-ui:$glasmioVersion")
// TEMP DEBUG dep for icon probe; remove after diagnosis.
implementation("io.github.nevodev:sfcompose:0.1.2")
    // The ComposeView is embedded into the host app's live view tree, which
    // has no ComponentActivity behind it; a fallback LifecycleOwner is
    // installed when the tree does not carry one. The leaf artifact is
    // declared directly because the KMP root module's android variant does
    // not reliably reach the Kotlin compile classpath.
    implementation("androidx.lifecycle:lifecycle-runtime-android:2.9.4")
    // The standalone control-surface Activity (own process, not the hook path).
    implementation("androidx.activity:activity-compose:1.10.1")
    // r38 unit tests: pure-JVM truth tables for the motion math / gate / scrim
    // formulas (src/test). JUnit 4 only; the gate is gradlew testDebugUnitTest.
    testImplementation("junit:junit:4.13.2")
}

/* ------------------------------------------------------------------ */
/* LSPosed metadata + signing chain                                    */
/*                                                                     */
/* META-INF/xposed has to live inside the signed APK, so the packaged  */
/* release APK is rewritten with the metadata entries, re-aligned and  */
/* re-signed with the same debug key AGP used. The same rewrite drops  */
/* the 74 MB SFCompose asset catalog and the liquid-menu JNI library   */
/* glasmio-glass carries: nothing here ever draws an SfIcon or opens a */
/* liquid menu, and both are dead weight in a module APK that gets     */
/* loaded into someone else's process. The final artifact keeps the    */
/* old build.sh naming: LiquidGlass-v<version>.apk at the repo root.   */
/* ------------------------------------------------------------------ */

val sdkDir: File = run {
    val props = Properties()
    val local = rootProject.file("local.properties")
    if (local.exists()) local.inputStream().use { props.load(it) }
    val dir = props.getProperty("sdk.dir")
        ?: System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
        ?: throw GradleException("sdk.dir is not set (local.properties or ANDROID_HOME)")
    file(dir)
}
val buildToolsDir = File(sdkDir, "build-tools/${android.buildToolsVersion}")
val moduleApkDir = layout.buildDirectory.dir("outputs/apk/release")
val injectedApk = layout.buildDirectory.file("outputs/apk/release/module-injected.apk")
val alignedApk = layout.buildDirectory.file("outputs/apk/release/module-aligned.apk")
val moduleApk = rootProject.file("LiquidGlass-v$moduleVersion.apk")

val injectXposedMetadata = tasks.register("injectXposedMetadata") {
    dependsOn("packageRelease")
    description = "Adds META-INF/xposed/* into the packaged APK and drops the unused SFCompose assets"
    inputs.dir(layout.projectDirectory.dir("META-INF/xposed"))
    outputs.file(injectedApk)
    doLast {
        val out = injectedApk.get().asFile
        val srcApk = moduleApkDir.get().asFile.listFiles()
            ?.firstOrNull {
                it.name.endsWith(".apk") && it.name != out.name && it.name != alignedApk.get().asFile.name
            }
            ?: throw GradleException("packageRelease produced no APK under ${moduleApkDir.get()}")
        val metaDir = layout.projectDirectory.dir("META-INF/xposed").asFile
        out.parentFile.mkdirs()
        // R8 strips reflectively-loaded entry classes when no keep rule
        // protects them; the defect only surfaces at runtime as a host
        // ClassNotFoundException. Assert the java_init.list entry class is
        // present in the packaged dex before injecting metadata.
        val entryClass = metaDir.resolve("java_init.list").readLines()
            .firstOrNull { it.isNotBlank() }
            ?: throw GradleException("META-INF/xposed/java_init.list has no entry class")
        val descriptor = "L" + entryClass.replace('.', '/') + ";"
        ZipFile(srcApk).use { zip ->
            val dexHasEntry = zip.entries().asSequence()
                .filter { it.name.startsWith("classes") && it.name.endsWith(".dex") }
                .any { e ->
                    zip.getInputStream(e).use { it.readBytes() }
                        .toString(Charsets.ISO_8859_1).contains(descriptor)
                }
            if (!dexHasEntry) {
                throw GradleException(
                    "R8 stripped the module entry class $entryClass from the packaged dex; " +
                        "check the -keep rule for the current package")
            }
            out.outputStream().use { fos ->
                ZipOutputStream(fos).use { zos ->
                    zip.entries().asSequence()
                        .filter { entry ->
                            val n = entry.name
                            !n.startsWith("META-INF/xposed/") &&
                                !(n.startsWith("assets/glasmio/sfcompose/") &&
                                    !n.endsWith("sfcompose/index.sfc") &&
                                    !n.endsWith("sfcompose/names.sfc") &&
                                    !n.endsWith("sfcompose/0.sfc")) &&
                                !(n.startsWith("lib/") &&
                                    n.contains("glasmio_liquid_menu_sdf"))
                        }
                        .forEach { entry ->
                            val dst = ZipEntry(entry.name)
                            if (entry.method == ZipEntry.STORED) {
                                dst.method = ZipEntry.STORED
                                dst.size = entry.size
                                dst.compressedSize = entry.compressedSize
                                dst.crc = entry.crc
                            }
                            zos.putNextEntry(dst)
                            zip.getInputStream(entry).use { it.copyTo(zos) }
                            zos.closeEntry()
                        }
                    metaDir.walkTopDown().filter { it.isFile }.sorted().forEach { f ->
                        val name = "META-INF/xposed/" +
                            f.relativeTo(metaDir).invariantSeparatorsPath
                        zos.putNextEntry(ZipEntry(name))
                        f.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
        }
    }
}

val zipalignModuleApk = tasks.register("zipalignModuleApk", Exec::class.java) {
    dependsOn(injectXposedMetadata)
    description = "Re-aligns the injected APK (the rewrite shifted every offset)"
    val tool = if (System.getProperty("os.name").contains("Windows", true)) {
        File(buildToolsDir, "zipalign.exe")
    } else {
        File(buildToolsDir, "zipalign")
    }
    executable(tool.absolutePath)
    args("-f", "-p", "4",
        injectedApk.get().asFile.absolutePath,
        alignedApk.get().asFile.absolutePath)
    inputs.file(injectedApk)
    outputs.file(alignedApk)
}

val signModuleApk = tasks.register("signModuleApk", JavaExec::class.java) {
    dependsOn(zipalignModuleApk)
    description = "Signs the module APK with the debug key as LiquidGlass-v$moduleVersion.apk"
    classpath(files(File(buildToolsDir, "lib/apksigner.jar")))
    mainClass.set("com.android.apksigner.ApkSignerTool")
    val keystore = File(System.getProperty("user.home"), ".android/debug.keystore")
    doFirst {
        if (!keystore.exists()) {
            throw GradleException("debug keystore missing: ${keystore.absolutePath}")
        }
        if (!moduleApk.parentFile.exists()) moduleApk.parentFile.mkdirs()
    }
    args("sign",
        "--ks", keystore.absolutePath,
        "--ks-pass", "pass:android",
        "--key-pass", "pass:android",
        "--ks-key-alias", "androiddebugkey",
        "--out", moduleApk.absolutePath,
        alignedApk.get().asFile.absolutePath)
}

// AGP registers variant tasks lazily; match live instead of resolving by name.
tasks.matching { it.name == "assembleRelease" }.configureEach {
    dependsOn(signModuleApk)
}
tasks.register("moduleApk") {
    description = "Builds and signs LiquidGlass-v$moduleVersion.apk"
    dependsOn(signModuleApk)
}
