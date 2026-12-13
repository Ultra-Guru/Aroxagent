package com.apex.agent.di

import android.content.Context
import com.apex.agent.cluster.ClusterSettingsStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Agent 集群 DI —— 与 Coding 模式隔离的独立工作面装配：
 * - [ClusterSettingsStore]：集群设置（槽位上限 / 默认后端 / 置顶上限 / ticker 速度 / 回放级别）；
 * - 槽位代理 [com.apex.agent.cluster.ApexClusterSlotAgent] 自带 @Singleton @Inject 构造注入；
 * - [com.apex.agent.cluster.runtime.ClusterRuntime] 由 ClusterViewModel 按任务构造（一次 run 一个实例），
 *   不进 DI 容器：运行时持有任务现场，跨任务复用没有意义。
 */
@Module
@InstallIn(SingletonComponent::class)
object ClusterModule {

    @Provides
    @Singleton
    fun provideClusterSettingsStore(@ApplicationContext context: Context): ClusterSettingsStore =
        ClusterSettingsStore(context)
}
