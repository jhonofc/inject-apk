package com.stokeenvios.injectids

import android.view.accessibility.AccessibilityNodeInfo

data class ParsedStopFrame(
    val stop: String?,
    val cliente: String?,
    val endereco: String?,
    val obs: String?,
    val telefone: String?,
    val ids: List<String>,
    val allTexts: List<String> = emptyList()
)

object StopScreenParser {

    private const val ID_STOP = "com.mercadoenvios.logistics:id/flux_components_toolbar_title"
    private const val ID_CLIENTE = "com.mercadoenvios.logistics:id/detail_stops_row_title"
    private const val ID_ENDERECO = "com.mercadoenvios.logistics:id/components_row_address_title"
    private const val ID_OBS = "com.mercadoenvios.logistics:id/detail_row_paragraph_text"
    private const val ID_PACOTE = "com.mercadoenvios.logistics:id/detail_stop_package_detail_row_text_left"

    fun parse(root: AccessibilityNodeInfo): ParsedStopFrame {
        var stop: String? = null
        var cliente: String? = null
        var endereco: String? = null
        var obs: String? = null
        val ids = LinkedHashSet<String>()

        fun visit(node: AccessibilityNodeInfo) {
            val viewId = node.viewIdResourceName
            val text = node.text?.toString()?.trim().orEmpty()



            if (viewId != null && text.isNotEmpty()) {
                when (viewId) {
                    ID_STOP -> {
                        val numero = text.filter { it.isDigit() }
                        if (numero.isNotEmpty()) stop = numero
                    }
                    ID_CLIENTE -> {
                        if (cliente.isNullOrBlank()) cliente = text
                    }
                    ID_ENDERECO -> {
                        if (endereco.isNullOrBlank()) endereco = text
                    }
                    ID_OBS -> {
                        val lower = text.lowercase()
                        if (obs.isNullOrBlank() &&
                            (lower.startsWith("residencial") || lower.startsWith("trabalho"))
                        ) {
                            obs = text
                        }
                    }
                    ID_PACOTE -> {
                        val idPacote = text.filter { it.isDigit() }
                        if (idPacote.length >= 6) {
                            ids.add(idPacote)
                        }
                    }
                }
            }

            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                visit(child)
                child.recycle()
            }
        }

        visit(root)

        return ParsedStopFrame(
            stop = stop,
            cliente = cliente,
            endereco = endereco,
            obs = obs,
            telefone = null,
            ids = ids.toList(),

        )
    }
}
