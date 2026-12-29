import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.2.20"
    kotlin("plugin.serialization") version "2.2.20"
    `java-library`
    `maven-publish`
    id("org.jetbrains.dokka-javadoc") version "2.1.0"
    id("ru.vyarus.animalsniffer") version "2.0.1"
}

group = "co.postco"
version = "0.1.0-preview.2"

repositories { mavenCentral() }

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    signature("net.sf.androidscents.signature:android-api-level-21:5.0.1_r2@signature")
    testImplementation(kotlin("test"))
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget = JvmTarget.JVM_1_8
        allWarningsAsErrors = true
        freeCompilerArgs.add("-Xjdk-release=1.8")
    }
}

java {
    targetCompatibility = JavaVersion.VERSION_1_8
    withSourcesJar()
}

animalsniffer {
    sourceSets = listOf(project.sourceSets.main.get())
    // Kotlin data classes call the static hashCode of these, which Android's D8 backports.
    ignore("java.lang.Boolean", "java.lang.Integer", "java.lang.Long")
}

val javadocJar by tasks.registering(Jar::class) {
    from(tasks.dokkaGeneratePublicationJavadoc.flatMap { it.outputDirectory })
    archiveClassifier = "javadoc"
}

tasks.withType<Jar>().configureEach {
    from("LICENSE") { into("META-INF") }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            artifact(javadocJar)
            pom {
                name = "PostCo Returns for Kotlin"
                description = "Developer preview of the PostCo headless returns client for Android and the JVM."
                url = "https://github.com/PostCo/headless-returns-kotlin"
                inceptionYear = "2026"
                organization {
                    name = "PostCo"
                    url = "https://github.com/PostCo"
                }
                developers {
                    developer {
                        name = "PostCo"
                        organization = "PostCo"
                        organizationUrl = "https://github.com/PostCo"
                    }
                }
                licenses {
                    license {
                        name = "PostCo developer preview for local evaluation"
                        url = "https://github.com/PostCo/headless-returns-kotlin/blob/main/LICENSE"
                    }
                }
                scm {
                    url = "https://github.com/PostCo/headless-returns-kotlin"
                    connection = "scm:git:https://github.com/PostCo/headless-returns-kotlin.git"
                    developerConnection = "scm:git:ssh://git@github.com/PostCo/headless-returns-kotlin.git"
                }
            }
        }
    }
    repositories {
        maven {
            name = "dist"
            url = uri(layout.buildDirectory.dir("maven-repo"))
        }
    }
}

tasks.register<Zip>("distMaven") {
    description = "Zips the unsigned Maven repository layout."
    dependsOn("publishMavenPublicationToDistRepository")
    from(layout.buildDirectory.dir("maven-repo")) { exclude("**/maven-metadata.xml*") }
    archiveFileName = "postco-returns-${project.version}-maven.zip"
    destinationDirectory = layout.buildDirectory.dir("distributions")
}

tasks.register<JavaExec>("demo") {
    description = "Runs a refund against a fake API on 127.0.0.1 with made-up data."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "co.postco.returns.DemoKt"
}

tasks.test {
    useJUnitPlatform()
}
