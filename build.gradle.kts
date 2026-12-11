plugins {
    kotlin("jvm")
}
val buildVersion = providers.gradleProperty("version").get() +
    providers.gradleProperty("versionSuffix").orElse("").get()
allprojects {
    group = property("group").toString()
    version = buildVersion

    repositories {
        // 阿里云镜像在前，缓解 repo.maven.apache.org 在部分网络下的大文件 TLS 中断；
        // 镜像未命中时回落 mavenCentral。
        maven("https://maven.aliyun.com/repository/public")
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/")
        maven("https://plugins.gradle.org/m2/")
    }
}

subprojects {
    apply(plugin = "java")

    configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(21))
        }
    }

    tasks.withType<JavaCompile> {
        options.encoding = "UTF-8"
    }

    tasks.withType<Test> {
        useJUnitPlatform()
    }
}
