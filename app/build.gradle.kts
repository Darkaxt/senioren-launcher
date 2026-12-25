import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

// Release signing. The key and its password never enter the repository: a git-ignored
// signing.properties beside settings.gradle.kts names the keystore, the file holding its password
// and the key alias. Without that file a release build is simply left unsigned.
val signingProps = Properties().apply {
    val f = rootProject.file("signing.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val releaseKeystore = signingProps.getProperty("storeFile")?.let { file(it) }?.takeIf { it.exists() }
val releasePassword = signingProps.getProperty("passwordFile")?.let { file(it) }
    ?.takeIf { it.exists() }?.readText()?.trim()

android {
    namespace = "com.seniorenlauncher"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.seniorenlauncher"
        minSdk = 26
        targetSdk = 36
        versionCode = 18
        versionName = "0.8.11"
        // No self-update in this fork. Upstream's updater fetches the original author's GitHub
        // releases, signed with another key, and would put install prompts on her screen and send
        // her phone to a server outside the family's premises. Updates come from the family.
        manifestPlaceholders["launcherUpdatesEnabled"] = "false"
        buildConfigField("boolean", "SELF_UPDATE", "false")
        manifestPlaceholders["launcherAppLabel"] = "@string/app_name"
    }

    signingConfigs {
        create("release") {
            if (releaseKeystore != null && releasePassword != null) {
                storeFile = releaseKeystore
                storePassword = releasePassword
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = releasePassword
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-dev"
            manifestPlaceholders["launcherUpdatesEnabled"] = "false"
            manifestPlaceholders["launcherAppLabel"] = "@string/app_name_debug"
            resValue("string", "app_name_debug", "Senioren Launcher (test)")
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseKeystore != null && releasePassword != null) signingConfig = signingConfigs.getByName("release")
            // A one-off bridge for moving a phone from the debug package to this one: the same
            // package and key, but debuggable, so run-as can copy the debug build's data in. The
            // real release is installed over it straight afterwards, keeping that data.
            //   :app:assembleRelease -PmigrationDebuggable
            isDebuggable = project.hasProperty("migrationDebuggable")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.play.services.location)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.material)
    implementation(libs.coil.compose)

    // Retrofit for Updates
    implementation(libs.retrofit.core)
    implementation(libs.retrofit.gson)
    implementation(libs.okhttp.logging)

    // CameraX for Magnifier
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    // Media3 for Radio Playback
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.ui)

    testImplementation("junit:junit:4.13.2")
    // The real org.json, because the one in android.jar is a stub that throws in a unit test.
    // RemoteMessages is the wire format three codebases have to agree on -- this launcher, the
    // caregivers' app and the relay -- so it is the last thing that should go untested.
    testImplementation("org.json:json:20240303")
    debugImplementation(libs.androidx.compose.ui.tooling)
}

tasks.withType<Test>().configureEach {
    val fixtures = rootProject.file("protocol/legacy-replies.tsv")
    inputs.file(fixtures)
    systemProperty("ecosystemReplyFixtures", fixtures.absolutePath)
}
