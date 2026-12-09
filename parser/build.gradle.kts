import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    testImplementation(libs.junit)
}

// GoldenOutputTest: -Pgolden.update=true regenerates expected.txt; -Pgolden.corpus/-Pgolden.out run a private corpus.
tasks.test {
    listOf("golden.update", "golden.corpus", "golden.out").forEach { k ->
        project.findProperty(k)?.let { systemProperty(k, it.toString()) }
    }
}
