plugins { id("com.android.application"); kotlin("android"); id("org.jetbrains.kotlin.plugin.compose") }
android {
    namespace = "pt.escala.offline"
    compileSdk = 36
    defaultConfig {
        applicationId = "pt.escala.offline"; minSdk = 26; targetSdk = 36; versionCode = 19; versionName = "0.5.11"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    testBuildType = if (providers.gradleProperty("personalDeviceTests").orNull == "true") "personal" else "debug"
    buildFeatures { compose = true; buildConfig = true }
    buildTypes {
        getByName("debug") { buildConfigField("boolean", "PERSONAL_DATA", "false") }
        getByName("release") { buildConfigField("boolean", "PERSONAL_DATA", "false") }
        create("personal") {
            initWith(getByName("debug"))
            matchingFallbacks += listOf("debug")
            buildConfigField("boolean", "PERSONAL_DATA", "true")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    sourceSets.getByName("personal").assets.srcDir(rootProject.file("private/android-bootstrap"))
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

    testOptions { unitTests.isIncludeAndroidResources = true }
}
dependencies {
    implementation(project(":parser"))
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.10.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

tasks.matching { it.name == "prePersonalBuild" }.configureEach {
    doFirst {
        check(rootProject.file("private/android-bootstrap/bootstrap.json").isFile) { "Run scripts/prepare-personal.ps1 first. Personal APK must stay private." }
    }
}
