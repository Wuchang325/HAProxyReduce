plugins {
    kotlin("jvm")
}

val nettyVersion: String = findProperty("nettyVersion") as String? ?: "4.1.79.Final"
val snakeYamlVersion: String = findProperty("snakeyamlVersion") as String? ?: "2.2"
val bstatsBaseVersion: String = findProperty("bstatsBaseVersion") as String? ?: "3.0.0"
val slf4jVersion: String = findProperty("slf4jVersion") as String? ?: "2.0.9"
val packetEventsVersion: String = findProperty("packetEventsVersion") as String? ?: "2.15.0"

repositories {
    maven("https://maven.aliyun.com/repository/public")
    mavenCentral()
    maven("https://repo.codemc.io/repository/maven-releases/")
}

dependencies {
    compileOnly("org.yaml:snakeyaml:$snakeYamlVersion")
    compileOnly("io.netty:netty-codec:$nettyVersion")
    compileOnly("com.github.retrooper:packetevents-api:$packetEventsVersion")
    compileOnly("org.bstats:bstats-base:$bstatsBaseVersion")
    compileOnly("org.slf4j:slf4j-api:$slf4jVersion")
    compileOnly(kotlin("stdlib-jdk8"))
    testImplementation(kotlin("test-junit5"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")
    testImplementation("org.yaml:snakeyaml:$snakeYamlVersion")
    testImplementation("io.netty:netty-codec:$nettyVersion")
    testImplementation("com.github.retrooper:packetevents-api:$packetEventsVersion")
    testImplementation("org.slf4j:slf4j-api:$slf4jVersion")
    testRuntimeOnly("org.slf4j:slf4j-simple:$slf4jVersion")
}

kotlin {
    jvmToolchain(21)
}
