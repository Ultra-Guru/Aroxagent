plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // 集群全域共享的数据模型 / ID / 枚举 / 流事件 schema：纯 Kotlin JVM，
    // 只依赖 coroutines + serialization-json，不依赖任何既有引擎模块
    // （接入方向只能是 cognition / engine / tools / app -> model）。
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)

    // Unit testing (pure-JVM src/test)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
