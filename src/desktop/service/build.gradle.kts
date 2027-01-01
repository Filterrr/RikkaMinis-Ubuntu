plugins { kotlin("jvm"); kotlin("plugin.serialization"); application }
kotlin { jvmToolchain(17) }
dependencies {
    implementation(project(":shared-core"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    testImplementation(kotlin("test-junit"))
}
application { mainClass.set("com.rikkaminis.desktop.MainKt"); applicationName = "rikka-service" }
tasks.test { maxParallelForks = 1 }
