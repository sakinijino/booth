plugins {
    id("com.android.application")
}

val speechResources = layout.buildDirectory.dir("generated/speech/res")
val prepareSpeech by tasks.registering(Sync::class) {
    from("../../testdata/speech_en_8k.wav")
    into(speechResources.map { it.dir("raw") })
}

android {
    namespace = "com.sakinijino.booth.fixture"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.sakinijino.booth.fixture"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets.getByName("debug").res.directories.add(speechResources.get().asFile.path)
    androidResources.noCompress.add("wav")
}

androidComponents {
    beforeVariants(selector().all()) { it.enable = it.buildType == "debug" }
}

tasks.named("preBuild") { dependsOn(prepareSpeech) }
