plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    // P2第一批新增:CalibrationModel 使用 @Serializable,需要序列化编译器插件生成 serializer();
    // 版本与现有 Kotlin/Compose 编译插件保持一致(2.2.10),不单独引入不同版本。
    id("org.jetbrains.kotlin.plugin.serialization")
}
val personalDemoAssetsDir = providers.gradleProperty("personalDemoAssetsDir")
if (personalDemoAssetsDir.isPresent) {
    layout.buildDirectory.set(rootProject.layout.buildDirectory.dir("personal-demo/app"))
}

android {
    namespace = "dev.skypiano.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.skypiano.app"
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "dev.skypiano.app.P2DeviceChecks"
        versionCode = 31
        versionName = "0.0.31"
    }
    personalDemoAssetsDir.orNull?.let { directory ->
        sourceSets.getByName("debug").assets.srcDir(file(directory))
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
}
dependencies {
    implementation("com.google.ai.edge.litert:litert:1.4.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation("junit:junit:4.13.2")
    implementation(platform("androidx.compose:compose-bom:2025.08.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    // DataStore(Preferences):截至本批开发时的稳定正式版,minSdk21+,与现有 Kotlin 2.2.10/Compose/compileSdk36 无冲突。
    implementation("androidx.datastore:datastore-preferences:1.1.1")
}



tasks.withType<Test>().configureEach {
    providers.gradleProperty("basicPitchCheckDir").orNull?.let {
        inputs.dir(it)
        systemProperty("basicPitchCheckDir", it)
    }
    providers.gradleProperty("scoreSamplesDir").orNull?.let { systemProperty("scoreSamplesDir", it) }
}




