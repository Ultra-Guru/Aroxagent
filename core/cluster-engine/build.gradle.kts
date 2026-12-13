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
    // Agent 集群的运行时与状态原语：事件日志 / 黑板 CAS / 槽位钱包 / 工作区租约 /
    // 运行作用域 / 状态机 / 调度 / 检查点 / 审计信封 / 斜杠命令。纯 Kotlin JVM，
    // 只依赖 cluster-model / cluster-cognition / cluster-tools；真实执行经端口注入。
    api(project(":core:cluster-model"))
    api(project(":core:cluster-cognition"))
    api(project(":core:cluster-tools"))
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)

    // Unit testing (pure-JVM src/test)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
