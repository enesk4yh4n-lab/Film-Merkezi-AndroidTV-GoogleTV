plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

val isolatedQa = providers.gradleProperty("qaIsolated").orNull == "true"
val sdkAcceptance = providers.gradleProperty("qaSdkAcceptance").orNull == "true"
require(!sdkAcceptance || isolatedQa) { "qaSdkAcceptance requires qaIsolated=true" }
val defaultAbis = listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
val qaAbi = providers.gradleProperty("qaAbi").orNull
val qaVersionCode = providers.gradleProperty("qaVersionCode").orNull?.toInt()
val iptvQa = providers.gradleProperty("qaIptv").orNull == "true"
val releaseQa = providers.gradleProperty("qaReleaseProbe").orNull == "true"
require(!releaseQa || iptvQa) { "qaReleaseProbe requires the isolated IPTV QA application" }
require(!iptvQa || isolatedQa) { "qaIptv requires qaIsolated=true" }
require(qaAbi == null || isolatedQa && qaAbi in defaultAbis) {
    "qaAbi requires qaIsolated=true and must name a supported ABI"
}
require(qaVersionCode == null || isolatedQa && qaVersionCode >= 49) { "qaVersionCode requires an isolated QA build" }

android {
    namespace = "app.filmmerkezi.tv"
    compileSdk = 37
    defaultConfig {
        applicationId = if(releaseQa) "app.filmmerkezi.tv.qa.iptv.release" else if(iptvQa) "app.filmmerkezi.tv.qa.iptv" else if(isolatedQa) "app.filmmerkezi.tv.qa" else "app.filmmerkezi.tv"
        minSdk = 23
        targetSdk = 36
        versionCode = if(providers.gradleProperty("migrationBuild").orNull=="true")35 else qaVersionCode ?: 64
        versionName = if(providers.gradleProperty("migrationBuild").orNull=="true") "0.11.5" else providers.gradleProperty("qaLabel").orNull?.let{
            require(it.matches(Regex("[a-z][a-z0-9-]{0,39}"))){"Invalid local QA label"};"local-$it"
        }?:"2.1.2"
        buildConfigField("boolean","MIGRATION",(providers.gradleProperty("migrationBuild").orNull=="true").toString())
        ndk { abiFilters += if(qaAbi == null) defaultAbis else listOf(qaAbi) }
        testInstrumentationRunner = if(providers.gradleProperty("distributionProbe").orNull=="true") "app.filmmerkezi.tv.updates.DistributionProbeRunner" else if(providers.gradleProperty("frameworkProbe").orNull=="true") "app.filmmerkezi.tv.probe.PreservationProbe" else "androidx.test.runner.AndroidJUnitRunner"
    }
    sourceSets.getByName("main").java.srcDir("../shared/src")
    buildFeatures { buildConfig=true }
    if(sdkAcceptance)testBuildType="release"
    sourceSets.getByName("main").java.srcDir("../sharedCatalog/src")
    sourceSets.getByName("main").res.srcDir("../shared/res")
    sourceSets.getByName("test").java.srcDir("../shared/test")
    if(providers.gradleProperty("migrationBuild").orNull=="true") {
        sourceSets.getByName("main").java.srcDir("../legacyFixtures/src")
    } else {
        sourceSets.getByName("test").java.srcDir("../legacyFixtures/src")
        sourceSets.getByName("androidTest").java.srcDir("../legacyFixtures/src")
    }
    buildTypes {
        getByName("debug") {
            if (providers.gradleProperty("unsignedDebug").orNull == "true") signingConfig = null
        }
        getByName("release") {
            isMinifyEnabled = true; isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if(sdkAcceptance) {
                testProguardFiles("proguard-test.pro")
                proguardFiles("proguard-qa-host.pro")
            }
            // Distribution keys stay outside Gradle, the checkout and CI.
            signingConfig = if(sdkAcceptance)signingConfigs.getByName("debug") else null
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
        isCoreLibraryDesugaringEnabled = true
    }
    lint { abortOnError = true }
    packaging {
        resources.excludes += listOf("META-INF/DEPENDENCIES", "META-INF/INDEX.LIST")
        // The universal sideload APK carries all four AVIF libraries. Android extracts the matching one.
        jniLibs.useLegacyPackaging = true
    }
}

tasks.register<JavaExec>("exportSiteSpecs") {
    dependsOn("compileDebugUnitTestKotlin")
    classpath=tasks.named<Test>("testDebugUnitTest").get().classpath
    mainClass.set("app.filmmerkezi.tv.core.SiteSpecExport")
    args(layout.buildDirectory.file("site-specs.json").get().asFile.absolutePath)
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11) } }
tasks.withType<Test>().configureEach {
    // Manual live captures must rerun when the selected provider changes.
    if(name=="testDebugUnitTest")for (variable in listOf("FM_PILOT_LIVE", "FM_PILOT_SITES", "FM_PILOT_OUTPUT", "FM_PILOT_FILMCI_QUERY")) {
        inputs.property(variable, providers.environmentVariable(variable).orElse(""))
    }
}
configurations.matching { it.name.contains("UnitTest") && it.name.endsWith("Classpath") }.configureEach {
    resolutionStrategy.dependencySubstitution {
        substitute(module("com.squareup.okhttp3:okhttp")).using(module("com.squareup.okhttp3:okhttp-jvm:5.5.1"))
            .because("JVM tests need the JVM public-suffix resource, not Android assets")
    }
}
dependencies {
    implementation("com.google.zxing:core:3.4.1")
    implementation(project(":pluginApi"))
    if(findProject(":addonRuntime")!=null){
        testImplementation(project(":addonRuntime"))
        androidTestImplementation(project(":addonRuntime"))
        if(providers.gradleProperty("migrationBuild").orNull=="true")runtimeOnly(project(":addonRuntime"))
    }
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    if(providers.gradleProperty("migrationBuild").orNull=="true") {
        implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.26.5")
    } else {
        testImplementation("com.github.TeamNewPipe:NewPipeExtractor:v0.26.5")
        androidTestImplementation("com.github.TeamNewPipe:NewPipeExtractor:v0.26.5")
    }
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jsoup:jsoup:1.23.2")
    compileOnly("org.jspecify:jspecify:1.0.0")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.11.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    implementation("androidx.leanback:leanback:1.2.0")
    implementation("com.github.bumptech.glide:glide:4.16.0")
    implementation("com.github.bumptech.glide:okhttp3-integration:4.16.0")
    implementation("org.aomedia.avif.android:avif:1.3.0.841110fd")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
