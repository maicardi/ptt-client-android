package com.github.devapro.pttdroid.di

import com.github.devapro.pttdroid.internalserver.InternalPttServer
import org.koin.core.module.Module
import com.github.devapro.pttdroid.delivery.*
import com.github.devapro.pttdroid.domain.DeliverySession
import com.github.devapro.pttdroid.network.TenantApi
import com.github.devapro.pttdroid.network.TenantCredentials
import java.io.File

/**
 * The on-device relay only exists on the JVM (it embeds a Ktor CIO server, unavailable on the
 * targets this app does not yet build for). Both JVM platforms — Android and desktop — call this
 * from their own DI module (`SharedDiAndroid.kt`, `SharedDiDesktop.kt`) rather than duplicating
 * the binding, since `jvmCommonMain` is exactly the source set they already share
 * (`shared/build.gradle.kts`).
 */
internal fun Module.jvmDi(deliveryRoot: org.koin.core.scope.Scope.() -> File) {
    single { InternalPttServer() }
    single { PersistentVoiceOutbox(File(deliveryRoot(),"outbox")) }
    single { PersistentDeliveryInbox(File(deliveryRoot(),"inbox")) }
    single { DirectDeliveryApi() }
    single { DirectContactCache(File(deliveryRoot(),"contacts.json")) }
    single { GroupWithdrawalQueue(File(deliveryRoot(),"withdrawals")) }
    single { LiveDirectEvidence(File(deliveryRoot(),"live-direct-proof.json")) }
    single { DirectLiveTransport(get()) }
    single { DeliveryHistory(get(),get()) }
    single { val api=get<DirectDeliveryApi>(); val history=get<DeliveryHistory>(); OutgoingDeliveryPump(get(),api::upload,history::sent) }
    single { val api=get<DirectDeliveryApi>(); val history=get<DeliveryHistory>(); IncomingDeliveryPump(get(),api::pending,api::audio,api::acknowledge,history::received,get<LiveDirectEvidence>()::inProgress) }
    single<DeliverySession> { ManagedDeliverySession(TenantCredentials(get()),TenantApi(),get(),get(),get(),get(),get(),get(),get(),get()) }
}
