import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    api("com.android.tools.smali:smali-dexlib2:3.0.3")
    api("com.android.tools.build:apksig:8.7.3")
    api("org.json:json:20240303")

    testImplementation("com.android.tools.smali:smali:3.0.3")
    testImplementation("junit:junit:4.13.2")
}
