import org.gradle.api.artifacts.transform.InputArtifact
import org.gradle.api.artifacts.transform.TransformAction
import org.gradle.api.artifacts.transform.TransformOutputs
import org.gradle.api.artifacts.transform.TransformParameters
import org.gradle.api.attributes.Attribute
import org.gradle.api.file.FileSystemLocation
import org.gradle.api.provider.Provider
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

abstract class StripDuplicateXmlStubs : TransformAction<TransformParameters.None> {
    @get:InputArtifact
    abstract val inputArtifact: Provider<FileSystemLocation>

    override fun transform(outputs: TransformOutputs) {
        val input = inputArtifact.get().asFile
        if ((!input.name.contains("ARSCLib", ignoreCase = true) && !input.name.contains("apktool-lib", ignoreCase = true)) || !input.name.endsWith(".jar")) {
            outputs.file(input)
            return
        }
        val out = outputs.file(input.name)
        val skipPrefixes = listOf(
            "android/content/res/XmlResourceParser",
            "android/util/AttributeSet",
            "android/util/TypedValue"
        )
        ZipFile(input).use { zf ->
            ZipOutputStream(out.outputStream().buffered()).use { zos ->
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (skipPrefixes.any { entry.name.startsWith(it) }) continue
                    zos.putNextEntry(ZipEntry(entry.name))
                    if (!entry.isDirectory) {
                        zf.getInputStream(entry).use { it.copyTo(zos) }
                    }
                    zos.closeEntry()
                }
            }
        }
    }
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.shadiao.manager"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.shadiao.manager"
        minSdk = 26
        targetSdk = 35
        versionCode = 103
        versionName = "4.6.65"

        val isEmulatorBuild = project.findProperty("emulatorBuild")?.toString()?.toBoolean() == true
        ndk {
            if (isEmulatorBuild) {
                abiFilters += listOf("arm64-v8a", "x86_64")
            } else {
                abiFilters += "arm64-v8a"
            }
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.kotlin_module",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            )
            pickFirsts += setOf(
                "META-INF/services/*"
            )
        }
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.3")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // Core Reverse Engineering & Packaging Libraries
    // 1. smali / baksmali
    implementation("com.android.tools.smali:smali:3.0.10")
    implementation("com.android.tools.smali:smali-baksmali:3.0.10")

    // Android binary resource/AXML reader-writer; Java-only, no native aapt2 required.
    implementation("io.github.reandroid:ARSCLib:1.4.0")

    // 2. jadx (DEX -> Java)
    implementation("io.github.skylot:jadx-core:1.5.6") {
        exclude(group = "org.slf4j", module = "slf4j-simple")
    }
    implementation("io.github.skylot:jadx-dex-input:1.5.6")

    // 3. apksig (APK signing)
    implementation("com.android.tools.build:apksig:9.5.1")

    // 4. apktool (resources & manifest decoding)
    implementation("org.apktool:apktool-lib:2.11.1") {
        exclude(group = "org.apache.commons", module = "commons-lang3")
        exclude(group = "commons-io", module = "commons-io")
    }
    implementation("org.apache.commons:commons-lang3:3.17.0")
    implementation("commons-io:commons-io:2.17.0")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
    implementation("com.github.luben:zstd-jni:1.5.6-8@aar")
    implementation("org.benf:cfr:0.152")
    implementation("org.vineflower:vineflower:1.11.2")
    implementation("org.bitbucket.mstrobel:procyon-compilertools:0.6.0")
    implementation("com.github.ThexXTURBOXx.dex2jar:dex-translator:2.4.39")
    implementation("io.github.java-diff-utils:java-diff-utils:4.18")
    implementation("commons-net:commons-net:3.11.1")
    implementation("com.github.mwiede:jsch:0.2.21")
    implementation("com.hierynomus:smbj:0.13.0")
    implementation("net.zetetic:sqlcipher-android:4.6.1")
    implementation("androidx.sqlite:sqlite:2.4.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.github.luben:zstd-jni:1.5.6-8")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
}

val strippedAttr = Attribute.of("strippedXmlStubs", Boolean::class.javaObjectType)
dependencies {
    registerTransform(StripDuplicateXmlStubs::class) {
        from.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "jar")
            .attribute(strippedAttr, false)
        to.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "jar")
            .attribute(strippedAttr, true)
    }
    attributesSchema {
        attribute(strippedAttr)
    }
    artifactTypes.getByName("jar") {
        attributes.attribute(strippedAttr, false)
    }
}
configurations.configureEach {
    exclude(group = "xmlpull", module = "xmlpull")
    if (name.contains("RuntimeClasspath", ignoreCase = true) || name.contains("CompileClasspath", ignoreCase = true)) {
        attributes.attribute(strippedAttr, true)
    }
}

tasks.withType<Test>().configureEach {
    doFirst {
        classpath = files(
            layout.buildDirectory.dir("tmp/kotlin-classes/debug"),
            layout.buildDirectory.file("intermediates/compile_app_classes_jar/debug/bundleDebugClassesToCompileJar/classes.jar")
        ) + classpath
    }
}
