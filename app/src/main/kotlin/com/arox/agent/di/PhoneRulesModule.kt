package com.arox.agent.di

import android.content.Context
import com.arox.agent.phone.PhoneAppRuleStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * 手机操控「逐应用规则」仓储（不碰 / 每步确认 / 照常）的 Hilt 供给。
 *
 * 进程级单例：设置页的编辑（[PhoneAppRuleStore.set] / [remove]）与工具层的只读
 * 消费（[com.arox.agent.phone.AndroidPhonePort.appRules]）共享同一份内存态，
 * 改设置即刻生效（无需重启）。
 */
@Module
@InstallIn(SingletonComponent::class)
object PhoneRulesModule {

    @Provides
    @Singleton
    fun providePhoneAppRuleStore(@ApplicationContext context: Context): PhoneAppRuleStore =
        PhoneAppRuleStore(context)
}
