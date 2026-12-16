import java.security.MessageDigest
import java.security.DigestInputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
val scienceSample = providers.gradleProperty("scienceSample").orNull == "true"
val tabletReplies = providers.gradleProperty("tabletReplies").orNull == "true"
val slimLibrary = providers.gradleProperty("slimLibrary").orNull == "true"
// A checkout without local book assets starts with the import screen.
val emptyLibrary = fileTree("src/main/assets/books").isEmpty && fileTree("src/main/assets/library").isEmpty
require(!slimLibrary || tabletReplies)
val scienceAssetsPath=if(slimLibrary)"generated/science-assets-slim" else "generated/science-assets"
require(!tabletReplies || scienceSample) { "Tablet replies require the private science preview" }
android {
    namespace = "com.qbook.reader"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.qbook.reader"
        minSdk = 26
        targetSdk = 37
        versionCode = if (tabletReplies) 89 else if (scienceSample) 43 else 41
        versionName = "0.2.39"
        manifestPlaceholders["appLabel"] = if (scienceSample) "Qbook Preview" else "Qbook"
        testInstrumentationRunner = when {
            providers.gradleProperty("readerStateAudit").isPresent -> "com.qbook.reader.StateAuditRunner"
            providers.gradleProperty("readerOptimizedValidation").isPresent -> "com.qbook.reader.OptimizedSmokeRunner"
            else -> "androidx.test.runner.AndroidJUnitRunner"
        }
        testProguardFiles("test-proguard-rules.pro")
    }
    buildFeatures { compose = true }
    // Keep the service, resources and permission declaration out of ordinary builds.
    if (!tabletReplies) sourceSets.getByName("main").kotlin.directories.add("src/standard/kotlin")
    if (!scienceSample && emptyLibrary) {
        sourceSets.getByName("main").assets.directories.add("src/emptyLibrary/assets")
    }
    if (scienceSample) {
        sourceSets.getByName("main").assets.setSrcDirs(listOf(layout.buildDirectory.dir(scienceAssetsPath)))
        androidResources.noCompress += "qbook"
    }
    buildTypes {
        if (scienceSample) create("science") {
            initWith(getByName("debug"))
            isDebuggable = false
            applicationIdSuffix = ".science"
            versionNameSuffix = if (slimLibrary) "-science.49" else if (tabletReplies) "-science.49.setup" else "-science.3"
            matchingFallbacks += "debug"
        }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"),"proguard-rules.pro")
        }
        create("optimized") {
            initWith(getByName("release"))
            // Local emulator updates retain the existing development signing identity.
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            matchingFallbacks += "release"
        }
        create("validation") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".validation"
            matchingFallbacks += "debug"
        }
        create("optimizedValidation") {
            initWith(getByName("optimized"))
            applicationIdSuffix = ".optimizedvalidation"
            matchingFallbacks += "release"
        }
    }
    if (tabletReplies) {
        sourceSets.getByName("science").apply {
            manifest.srcFile("src/tablet/AndroidManifest.xml")
            res.directories.add("src/tablet/res")
            kotlin.directories.add("src/tablet/kotlin")
        }
        sourceSets.getByName("test").kotlin.directories.add("src/tablet/test")
        sourceSets.getByName("androidTest").kotlin.directories.add("src/tablet/androidTest")
    }
    testBuildType = when {
        scienceSample -> "science"
        providers.gradleProperty("readerStateAudit").isPresent -> "optimized"
        providers.gradleProperty("readerOptimizedValidation").isPresent -> "optimizedValidation"
        providers.gradleProperty("readerValidation").isPresent -> "validation"
        else -> "debug"
    }
    if(providers.gradleProperty("readerOptimizedValidation").isPresent) {
        sourceSets.getByName("androidTest").java.setSrcDirs(listOf("src/optimizedSmoke/java"))
        sourceSets.getByName("androidTest").kotlin.directories.apply{clear();add("src/optimizedSmoke/java")}
    }
    if(providers.gradleProperty("readerStateAudit").isPresent) {
        sourceSets.getByName("androidTest").java.setSrcDirs(listOf("src/stateAudit/java"))
        sourceSets.getByName("androidTest").kotlin.directories.apply{clear();add("src/stateAudit/java")}
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}
if (scienceSample) {
    // Keep sample assets out of all normal APKs and omit the legacy bundled books in this build.
    androidComponents.beforeVariants { if (it.buildType != "science") it.enable = false }
    val prepareScienceAssets by tasks.registering(Sync::class) {
        from("src/main/assets") { include("reader/**") }
        from("../output/science-index") { include("library/catalog.json", "seek/*.json","contents/*.json","layout/*.json","gallery/*.json") }
        if (tabletReplies) from("../output/science-vectors") { include("figures/*.json","figures/*.svg") }
        from("../../output/scientific-library/series-sample") {
            include("covers/*.webp")
            if(!slimLibrary)include("packages/*.qbook")
        }
        inputs.property("slimLibrary",slimLibrary)
        val packages=layout.projectDirectory.dir("../../output/scientific-library/series-sample/packages")
        inputs.files(packages.asFileTree.matching{include("*.qbook")})
        into(layout.buildDirectory.dir(scienceAssetsPath))
        doLast {
            val originals=packages.asFile.listFiles()!!.filter{it.extension=="qbook"}.sortedBy{it.name}
            check(originals.size==93 && listOf("seek","covers").all { destinationDir.resolve(it).listFiles()?.size == 93 }
                && destinationDir.resolve("packages").listFiles().orEmpty().size==(if(slimLibrary)0 else 93)
                && destinationDir.resolve("library/catalog.json").isFile) { "Run packaging/android_sample.py first" }
            if(tabletReplies){
                destinationDir.resolve("library/packages.txt").bufferedWriter().use{out->
                    out.appendLine(if(slimLibrary)"local" else "setup")
                    for(file in originals){
                        val digest=MessageDigest.getInstance("SHA-256")
                        DigestInputStream(file.inputStream(),digest).use{input->
                            val buf=ByteArray(131072)
                            while(input.read(buf)!=-1)Unit
                        }
                        out.appendLine(file.nameWithoutExtension+" "+file.length()+" "+digest.digest().joinToString(""){"%02x".format(it)})
                    }
                }
            }
        }
    }
    tasks.named("preBuild") { dependsOn(prepareScienceAssets) }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.02.01"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.webkit:webkit:1.15.0")
    implementation("org.jsoup:jsoup:1.23.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.02.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

val verifyLibraryCatalog = tasks.register("verifyLibraryCatalog") {
    if (emptyLibrary) {
        val catalog = layout.projectDirectory.file("src/emptyLibrary/assets/library/catalog.json")
        inputs.file(catalog)
        doLast { check(catalog.asFile.readText().trim() == "[]") { "Expected an empty library catalog" } }
        return@register
    }
    val bookAssets=layout.projectDirectory.dir("src/main/assets/books")
    val catalogSources=layout.projectDirectory.file("src/main/assets/library/sources.sha256")
    inputs.files(fileTree(bookAssets){include("*.qbook")})
    inputs.file(catalogSources)
    inputs.file(layout.projectDirectory.file("src/main/assets/library/catalog.json"))
    doLast {
        val recorded=catalogSources.asFile.readLines().filter{it.isNotBlank()}.associate{line->
            val parts=line.split("  ",limit=2);parts[1] to parts[0]
        }
        val files=bookAssets.asFile.listFiles().orEmpty().filter{it.extension=="qbook"}
        val valid=files.map{it.name}.toSet()==recorded.keys && files.all{file->
            val digest=MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            digest.joinToString(""){"%02x".format(it)}==recorded[file.name]
        }
        check(valid){"Bundled books changed. Run python scripts/package_library_catalog.py to refresh the offline catalog."}
    }
}
tasks.named("preBuild"){dependsOn(verifyLibraryCatalog)}
