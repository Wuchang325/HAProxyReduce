plugins {
    kotlin("jvm")
    id("com.gradleup.shadow")
}

val nettyVersion: String = findProperty("nettyVersion") as String? ?: "4.1.79.Final"
val paperApiVersion: String = findProperty("paperApiVersion") as String? ?: "1.20.1-R0.1-SNAPSHOT"
val snakeYamlVersion: String = property("snakeyamlVersion").toString()
val bstatsBukkitVersion: String = findProperty("bstatsBukkitVersion") as String? ?: "3.0.2"
val packetEventsVersion: String = findProperty("packetEventsVersion") as String? ?: "2.15.0"
val pluginVersion = project.version.toString()

dependencies {
    // 依赖Common模块
    implementation(project(":common"))

    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")
    compileOnly("com.github.retrooper:packetevents-spigot:$packetEventsVersion") { isTransitive = false }
    compileOnly("com.github.retrooper:packetevents-api:$packetEventsVersion")
    compileOnly("io.netty:netty-codec:$nettyVersion")
    implementation("org.bstats:bstats-bukkit:$bstatsBukkitVersion")
    implementation(kotlin("stdlib-jdk8"))
    implementation("org.yaml:snakeyaml:$snakeYamlVersion")
}

tasks {
    shadowJar {
        archiveBaseName.set("HAProxyReduce-Paper")
        archiveClassifier.set("")

        // 重定位避免冲突
        relocate("org.bstats", "top.zient.haproxyreduce.bukkit.bstats")
        relocate("org.yaml.snakeyaml", "top.zient.haproxyreduce.libs.snakeyaml")

        mergeServiceFiles()
        filesMatching(listOf("META-INF/*.kotlin_module", "META-INF/services/**")) {
            duplicatesStrategy = DuplicatesStrategy.INCLUDE
        }
    }

    processResources {
        inputs.property("pluginVersion", pluginVersion)
        filteringCharset = "UTF-8"
        filesMatching("plugin.yml") {
            filter<org.apache.tools.ant.filters.FixCrLfFilter>()
            expand(mapOf("version" to pluginVersion))
        }
    }

    build {
        dependsOn(shadowJar)
    }
}

repositories {
    mavenCentral()
    maven("https://maven.aliyun.com/repository/public")
    maven("https://repo.papermc.io/repository/maven-public/") // 包含Bukkit和Paper依赖
    maven("https://repo.codemc.io/repository/maven-releases/")
}

kotlin {
    jvmToolchain(21)
}
