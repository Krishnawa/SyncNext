import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `java-library`
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api("com.github.mwiede:jsch:2.28.7")
    // Needed on Android for Ed25519 keys and curve25519 key exchange.
    api("org.bouncycastle:bcprov-jdk18on:1.84")
    // Android ships org.json itself; the jar is only needed to compile and to test on a PC.
    compileOnly("org.json:json:20240303")
    testImplementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}
