plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

val productionRoot = rootDir.resolve("../../src/android/app/src/main")
// Compile the real sources in this module (internal visibility is intentional).
// No copies, policy substitutes, fake Room implementations or native/provider code.
val productionPatterns = listOf(
    "conversation/*.kt",
    "data/ContextPolicy.kt", "data/TokenEstimator.kt", "data/ContextOffload.kt", "data/SessionTitleSanitizer.kt",
    "data/model/AgentContentPart.kt", "data/model/LLMMessage.kt", "data/model/LLMStreamChunk.kt", "data/model/LLMUsage.kt",
    "data/db/MessageEntity.kt", "data/db/ChatSessionEntity.kt", "data/db/ProjectDao.kt", "data/db/ProjectEntity.kt",
    "data/db/ProjectLessonDatabase.kt", "data/db/ProjectReplyDatabase.kt",
    "data/repository/Memory*.kt", "data/repository/Recall*.kt",
    "logging/AppLogger.kt", "logging/LogcatTailer.kt",
    "tools/FileTransactions.kt", "tools/TodoStore.kt", "tools/MemoryTools.kt",
    "agent/SoulRawEdit.kt", "workspace/MemoryRollupEngine.kt",
    "ui/chat/LessonsDialog.kt", "ui/chat/ProjectLessonLabels.kt", "ui/chat/ProjectActionDialogs.kt",
)
val generatedSources = layout.buildDirectory.dir("generated/production/java")
val generatedResources = layout.buildDirectory.dir("generated/production/res")
val stageProductionSources by tasks.registering(Sync::class) {
    from(productionRoot.resolve("java/com/openminis/app")) {
        include(productionPatterns)
        into("com/openminis/app")
    }
    into(generatedSources)
}
val stageProductionResources by tasks.registering(Sync::class) {
    from(productionRoot.resolve("res")) {
        include("values/strings.xml", "values-zh/strings.xml")
    }
    into(generatedResources)
}

android {
    namespace = "com.openminis.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.rikkaminis.verification.learning"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "offline-v35"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // This host must never become an install candidate for the ARM64 daily app.
        ndk { abiFilters += "x86_64" }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    sourceSets["main"].apply {
        java.srcDir(generatedSources)
        res.srcDir(generatedResources)
    }
    packaging.resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    lint { abortOnError = true }
}
tasks.named("preBuild") { dependsOn(stageProductionSources, stageProductionResources) }
// KSP may be scheduled alongside asset/resource work; give it an explicit input edge.
tasks.matching { it.name.startsWith("ksp") || it.name.startsWith("compile") }
    .configureEach { dependsOn(stageProductionSources) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.09.00")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("junit:junit:4.13.2")
}
