import java.io.File
import java.util.Properties

plugins {
    id("java-library")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

val r8Tool: Configuration by configurations.creating

fun resolveAndroidJar(): File {
    val localProps = rootProject.file("local.properties")
    var sdkDir: File? = null
    if (localProps.isFile) {
        val props = Properties()
        localProps.inputStream().use { props.load(it) }
        val propSdk = props.getProperty("sdk.dir")
        if (!propSdk.isNullOrBlank()) sdkDir = File(propSdk)
    }
    if (sdkDir == null) {
        val envSdk = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
        if (!envSdk.isNullOrBlank()) sdkDir = File(envSdk)
    }
    if (sdkDir == null || !sdkDir.isDirectory) {
        throw GradleException("Не найден Android SDK. Укажи sdk.dir в local.properties или ANDROID_HOME.")
    }
    val platformsDir = File(sdkDir, "platforms")
    val jars = platformsDir.listFiles()
        ?.map { File(it, "android.jar") }
        ?.filter { it.isFile }
        ?.sortedByDescending { it.parentFile.name }
        ?: emptyList()
    return jars.firstOrNull()
        ?: throw GradleException("Не найден android.jar в ${platformsDir.absolutePath}")
}

val androidJarFile = resolveAndroidJar()

val stubs by sourceSets.creating {
    java.srcDir("src/stubs/java")
    compileClasspath = files(androidJarFile)
}

dependencies {
    compileOnly(files(androidJarFile))
    compileOnly(stubs.output)
    testImplementation("org.json:json:20240303")
    testImplementation(files(androidJarFile))
    testImplementation(stubs.output)
    testImplementation("junit:junit:4.13.2")
    r8Tool("com.android.tools:r8:8.7.18")
}

tasks.withType<Test>().configureEach {
    doFirst {
        // Put org.json and compiled test/stub classes ahead of android.jar so real JSONObject/test stubs shadow SDK stubs.
        val orgJson = classpath.files.filter { it.name.contains("json") }
        val nonAndroid = classpath.files.filter { !it.name.contains("android.jar") && !it.name.contains("json") }
        val androidOnly = classpath.files.filter { it.name.contains("android.jar") }
        classpath = files(orgJson + nonAndroid + androidOnly)
    }
}

val dexOutputDir = layout.buildDirectory.dir("generated-dex")

val buildExtensionDex by tasks.registering(JavaExec::class) {
    dependsOn(tasks.named("jar"))
    val jarFile = tasks.named<Jar>("jar").flatMap { it.archiveFile }
    inputs.file(jarFile)
    inputs.file(androidJarFile)
    outputs.dir(dexOutputDir)

    classpath = r8Tool
    mainClass.set("com.android.tools.r8.D8")

    doFirst {
        val outDir = dexOutputDir.get().asFile
        outDir.deleteRecursively()
        outDir.mkdirs()
        args = listOf(
            "--release",
            "--min-api", "23",
            "--lib", androidJarFile.absolutePath,
            "--output", outDir.absolutePath,
            jarFile.get().asFile.absolutePath,
        )
    }

    doLast {
        val outDir = dexOutputDir.get().asFile
        val classesDex = File(outDir, "classes.dex")
        val targetDex = File(outDir, "extension.dex")
        if (classesDex.isFile) {
            classesDex.copyTo(targetDex, overwrite = true)
            classesDex.delete()
        }
    }
}
