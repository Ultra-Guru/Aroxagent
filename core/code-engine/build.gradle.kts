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
    // 引擎契约（ApexAgentEngine / AgentConfig / ConversationMemory）+ 工具注册表
    implementation(project(":core:agent-engine"))
    implementation(project(":core:tool-registry"))
    implementation(project(":core:llm-adapter"))
    implementation(project(":core:logging"))
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)

    // 2026-12：kit 三条思考线（standard-loop / loom-weave / courier-dispatch）已退役，
    // 对应的 api 依赖与 composite build 一并移除。

    // Unit testing (pure-JVM src/test)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
