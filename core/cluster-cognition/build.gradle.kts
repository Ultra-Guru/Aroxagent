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
    // Agent 集群的认知层：八相循环编排 / 认知策略（数据形态）/ 策略选择器 /
    // 证据门 / 仲裁 / 恢复路由 / 停止条件。纯 Kotlin JVM，只依赖 cluster-model，
    // 不依赖 ToolExecutor / LlmClient / 存储（真实执行经 ClusterPhaseHost 端口注入）。
    api(project(":core:cluster-model"))
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)

    // Unit testing (pure-JVM src/test)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
