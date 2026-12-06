plugins {
    kotlin("jvm")
    application
}

dependencies {
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.18.2")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.18.2")
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}

application { mainClass.set("dev.logguard.collector.CollectorKt") }
kotlin { jvmToolchain(21) }
tasks.test { useJUnitPlatform() }

