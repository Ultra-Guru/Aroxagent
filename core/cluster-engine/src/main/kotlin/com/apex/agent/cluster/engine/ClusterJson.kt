package com.apex.agent.cluster.engine

import kotlinx.serialization.json.Json

/**
 * 集群内部 JSON 口径：读入容忍未知键（schema 只增列不删列的向前兼容读取），
 * 写出默认值一并落盘（文件自洽，不依赖代码默认值）。
 */
object ClusterJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
}
