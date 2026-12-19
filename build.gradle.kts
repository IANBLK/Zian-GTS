import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    java
    id("net.neoforged.moddev") version "2.0.107"
    kotlin("jvm") version "2.4.21"
}

group = property("mod_group_id") as String
version = property("mod_version") as String

base {
    archivesName.set("zian-gts")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
    withSourcesJar()
}

neoForge {
    version = property("neo_version") as String

    runs {
        create("client") { client() }
        create("server") {
            server()
            programArgument("--nogui")
        }
    }

    mods {
        create("ziangts") {
            sourceSet(sourceSets.main.get())
        }
    }
    unitTest {
        enable()
        testedMod.set(mods.getByName("ziangts"))
    }
}

repositories {
    mavenCentral()
    maven("https://www.cursemaven.com")
    maven("https://cursemaven.com") { content { includeGroup("curse.maven") } }
    maven("https://maven.neoforged.net/releases")
    maven("https://thedarkcolour.github.io/KotlinForForge/")
    maven("https://maven.impactdev.net/repository/development/")
}

val journalProbeRuntime by configurations.creating

dependencies {
    add(journalProbeRuntime.name, "org.jetbrains.kotlin:kotlin-stdlib:2.4.21")
    add(journalProbeRuntime.name, "com.google.code.gson:gson:2.10.1")
    compileOnly("net.luckperms:api:5.4")
    testImplementation("net.luckperms:api:5.4")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testRuntimeOnly("curse.maven:zian-core-1883399:10400519")
    runtimeOnly("curse.maven:zian-core-1883399:10400519")
    implementation("thedarkcolour:kotlinforforge-neoforge:${property("kotlin_for_forge_version")}")
    implementation("curse.maven:cobblemon-687131:${property("cobblemon_file_id")}") {
        isTransitive = false
    }
}

tasks.processResources {
    inputs.property("version", project.version)
    filesMatching("META-INF/neoforge.mods.toml") {
        expand("version" to project.version)
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions.jvmTarget.set(JvmTarget.JVM_21)
    // API 2.2: runs on Kotlin for Forge 5.10+ even though we compile with Kotlin 2.4.
    compilerOptions.apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_2)
    compilerOptions.languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_2)
}

tasks.test {
    useJUnitPlatform()
    doFirst {
        // NeoForge tests use a transforming classloader; child JVMs need the real compiled outputs.
        systemProperty("ziangts.crashTestClasspath",
            files(sourceSets.main.get().output, sourceSets.test.get().output, journalProbeRuntime).asPath)
    }
    maxHeapSize = "2G"
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.jar {
    from("LICENSE") { into("META-INF") }
    manifest {
        attributes["Implementation-Title"] = project.property("mod_name")
        attributes["Implementation-Version"] = project.version
    }
}
