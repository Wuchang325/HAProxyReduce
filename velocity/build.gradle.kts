plugins {
   kotlin("jvm")
   id("com.gradleup.shadow")
}

val nettyVersion: String = findProperty("nettyVersion") as String? ?: "4.1.79.Final"
val snakeYamlVersion: String = findProperty("snakeyamlVersion") as String? ?: "2.2"
val bstatsVelocityVersion: String = findProperty("bstatsVelocityVersion") as String? ?: "3.0.2"
val packetEventsVersion: String = findProperty("packetEventsVersion") as String? ?: "2.15.0"
val releaseBuild: Boolean = findProperty("releaseBuild")?.toString()?.toBoolean() ?: true
// velocityApiVersion（release）/ velocitySnapshotApiVersion（snapshot）/ velocityNextApiVersion（兼容性验证矩阵，
// 传 -PvelocityVerificationApi=4.3.1 时启用 JDK 25 工具链编译）。
val velocityVerificationApi: String? = findProperty("velocityVerificationApi")?.toString()
val velocityApiVersion: String = velocityVerificationApi
    ?: property(if (releaseBuild) "velocityApiVersion" else "velocitySnapshotApiVersion").toString()
val pluginVersion = project.version.toString()
val pluginName = project.name

repositories {
   mavenCentral()
   maven("https://maven.aliyun.com/repository/public")
   maven("https://repo.papermc.io/repository/maven-public/")
   maven("https://repo.codemc.io/repository/maven-releases/")
   maven("https://plugins.gradle.org/m2/")
}

dependencies {
   implementation(project(":common"))
   compileOnly("com.velocitypowered:velocity-api:$velocityApiVersion")
   compileOnly("com.github.retrooper:packetevents-velocity:$packetEventsVersion") { isTransitive = false }
   compileOnly("com.github.retrooper:packetevents-api:$packetEventsVersion")
   compileOnly("io.netty:netty-codec:$nettyVersion")
   implementation("org.yaml:snakeyaml:$snakeYamlVersion")
   implementation("org.bstats:bstats-velocity:$bstatsVelocityVersion")
   implementation(kotlin("stdlib"))
}

kotlin {
   jvmToolchain(21)
   compilerOptions {
       freeCompilerArgs.add("-Xannotation-default-target=param-property")
   }
}

// Velocity 4.x 的 velocity-api 是 Java 25 字节码；用高版本 API 做兼容性验证编译时，
// 需要把编译工具链抬到 25（发布产物仍由默认 21 工具链产出，本配置仅在验证构建时生效）。
if (velocityVerificationApi != null) {
    project.the<org.gradle.api.plugins.JavaPluginExtension>().toolchain.languageVersion.set(JavaLanguageVersion.of(25))
    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
        // Kotlin 2.2 尚无 JVM_25 枚举值，用字符串形式设置（编译器接受 25）。
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.fromTarget("25"))
        }
    }
}

tasks.processResources {
    inputs.property("pluginVersion", pluginVersion)
    filesMatching("velocity-plugin.json") {
        filter { line ->
            line.replace("\${project.version}", pluginVersion)
                .replace("\${project.name}", pluginName)
        }
    }
}

tasks.shadowJar {
   archiveBaseName.set("HAProxyReduce-Velocity")
   archiveVersion.set(pluginVersion)
   archiveClassifier.set("")

   relocate("org.yaml.snakeyaml", "top.zient.haproxyreduce.libs.snakeyaml")
   relocate("org.bstats", "top.zient.haproxyreduce.velocity.bstats")
   mergeServiceFiles()
   filesMatching(listOf("META-INF/*.kotlin_module", "META-INF/services/**")) {
       duplicatesStrategy = DuplicatesStrategy.INCLUDE
   }
}

tasks.build {
   dependsOn(tasks.shadowJar)
}
