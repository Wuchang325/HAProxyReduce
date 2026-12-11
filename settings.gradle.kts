pluginManagement {
    // 兼容性验证矩阵（-PvelocityVerificationApi）需要 Kotlin 2.3+ 支持 JVM 25 目标；
    // 缺省（release/snapshot 构建）用 kotlinVersion。
    val verification = providers.gradleProperty("velocityVerificationApi").orElse("").get()
    val kotlinVersion: String = providers.gradleProperty("kotlinVersion").get()
    val kotlinVerificationVersion: String = providers.gradleProperty("kotlinVerificationVersion").get()
    val effectiveKotlinVersion = if (verification.isNotBlank()) kotlinVerificationVersion else kotlinVersion
    val shadowVersion: String = providers.gradleProperty("shadowPluginVersion").get()

    plugins {
        kotlin("jvm") version effectiveKotlinVersion
        id("com.gradleup.shadow") version shadowVersion
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.8.0"
}
rootProject.name = "HAProxyReduce"

include(":common")
include(":velocity")
include(":paper")
