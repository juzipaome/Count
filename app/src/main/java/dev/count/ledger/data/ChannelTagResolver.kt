package dev.count.ledger.data

import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationPlatform

object ChannelTagResolver {
    val standardChannelTagNames: List<String> = AutomationPlatform.entries.map { it.shortName }

    fun collectAutoChannelTagNames(
        task: RecognitionTask?,
        payload: AutomationDraftPayload?,
    ): List<String> = collectAutoChannelTagNames(task?.sourcePackage, payload)

    fun collectAutoChannelTagNames(
        sourcePackage: String?,
        payload: AutomationDraftPayload?,
        extraNamespaces: Collection<String> = emptyList(),
    ): List<String> {
        val platforms = buildList {
            AutomationPlatform.fromPackage(sourcePackage)?.let(::add)
            payload?.operationKey?.let(AutomationPlatform::fromOperationKey)?.let(::add)
            payload?.linkedIdentities?.forEach { identity ->
                AutomationPlatform.fromId(identity.namespace)?.let(::add)
            }
            payload?.scopedPlatformTradeIds?.forEach { scoped ->
                AutomationPlatform.fromId(scoped.namespace)?.let(::add)
            }
            payload?.scopedMerchantOrderNos?.forEach { scoped ->
                AutomationPlatform.fromId(scoped.namespace)?.let(::add)
            }
            extraNamespaces.forEach { ns ->
                AutomationPlatform.fromId(ns)?.let(::add)
            }
        }
        return platforms.map { it.shortName }.distinct()
    }
}
