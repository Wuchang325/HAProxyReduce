plugins {
    kotlin("jvm")
    id("com.gradleup.shadow")
}

val nettyVersion: String = findProperty("nettyVersion") as String? ?: "4.1.79.Final"
val paperApiVersion: String = findProperty("paperApiVersion") as String? ?: "1.20.1-R0.1-SNAPSHOT"
val snakeYamlVersion: String = property("snakeyamlVersion").toString()
val protocolLibVersion: String = findProperty("protocolLibVersion") as String? ?: "5.4.0"
val bstatsBukkitVersion: String = findProperty("bstatsBukkitVersion") as String? ?: "3.0.2"
val pluginVersion = project.version.toString()

dependencies {
    // 依赖Common模块
    implementation(project(":common"))

    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")
    compileOnly("net.dmulloy2:ProtocolLib:$protocolLibVersion") { isTransitive = false }
    compileOnly("io.netty:netty-codec:$nettyVersion")
    compileOnly("io.netty:netty-codec-haproxy:$nettyVersion")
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
        filesMatching("paper-plugin.yml") {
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
    maven("https://repo.papermc.io/repository/maven-public/") // 包含Bukkit和Paper依赖
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
    maven("https://repo.dmulloy2.net/repository/public/")
}

kotlin {
    jvmToolchain(21)
}
