import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    application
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

application {
    mainClass.set("dev.driggy.builder.MainKt")
    applicationDefaultJvmArgs = listOf("-Xmx3072m", "-Dfile.encoding=UTF-8")
}

evaluationDependsOn(":extension")
val buildExtensionDex = project(":extension").tasks.named("buildExtensionDex")

tasks.named<Copy>("processResources") {
    dependsOn(buildExtensionDex)
    from(project(":extension").layout.buildDirectory.dir("generated-dex")) {
        include("extension.dex")
        into("dev/driggy/builder")
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":patches"))

    testImplementation("junit:junit:4.13.2")
}
