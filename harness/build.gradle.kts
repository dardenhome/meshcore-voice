plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

kotlin {
    jvmToolchain(17)
}

application {
    mainClass.set("com.meshcore.voice.harness.MainKt")
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

dependencies {
    implementation(project(":core"))
    implementation("com.fazecast:jSerialComm:2.11.0")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}

// `./gradlew :harness:run --args="probe info"` must read the terminal's stdin when asked to.
tasks.named<JavaExec>("run") {
    standardInput = System.`in`
}
