plugins {
    id("com.android.application")
}

val protoVersion = "4.33.5"
val protoc by configurations.creating { isTransitive = false }
val os = System.getProperty("os.name")
val host = when {
    os.startsWith("Mac") -> "osx"
    os.startsWith("Windows") -> "windows"
    else -> "linux"
}
val cpu = if (System.getProperty("os.arch") in listOf("aarch64", "arm64")) "aarch_64" else "x86_64"
dependencies {
    protoc("com.google.protobuf:protoc:$protoVersion:$host-$cpu@exe")
    implementation("com.google.protobuf:protobuf-javalite:$protoVersion")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.core:core:1.17.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}

// Both clients compile the same .proto files. Keep generated code and tools out of Git.
val protoDir = file("../../protos")
val protoFiles = fileTree(protoDir) { include("**/*.proto") }
val generated = layout.buildDirectory.dir("generated/ast/java")
val generateAst by tasks.registering(Exec::class) {
    inputs.files(protoFiles, protoc)
    outputs.dir(generated)
    workingDir(protoDir)
    doFirst {
        val compiler = protoc.singleFile.copyTo(temporaryDir.resolve("protoc.exe"), overwrite = true)
        compiler.setExecutable(true)
        val output = generated.get().asFile
        output.deleteRecursively()
        output.mkdirs()
        commandLine(compiler, "--java_out=lite:$output", *protoFiles.files.map { it.relativeTo(protoDir) }.toTypedArray())
    }
}

val demoAssets = tasks.register<Sync>("prepareDemo") {
    from("../../testdata/replay") { include("harvard_en_zh_s2s.jsonl") }
    into(layout.buildDirectory.dir("generated/demo").get().asFile)
}

android {
    namespace = "com.sakinijino.booth"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.sakinijino.booth"
        minSdk = 29
        targetSdk = 37
        versionCode = providers.gradleProperty("boothVersionCode").getOrElse("2000002").toInt()
        versionName = providers.gradleProperty("boothVersionName").getOrElse("2.0.2")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets {
        getByName("main") {
            java.directories.add(generated.get().asFile.path)
            assets.directories.add(layout.buildDirectory.dir("generated/demo").get().asFile.path)
        }
        getByName("androidTest").assets.directories.add("../../testdata/replay")
    }
}

tasks.named("preBuild") { dependsOn(generateAst, demoAssets) }
