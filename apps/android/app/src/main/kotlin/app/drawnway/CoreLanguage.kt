package app.drawnway

import app.drawnway.core.Language
import java.util.Locale

/** The core picks the closest language it speaks; English when there is none. */
internal fun coreLanguage(tag: String): Language =
    when (Locale.forLanguageTag(tag).language) {
        "pt" -> Language.PORTUGUESE_BRAZIL
        "es" -> Language.SPANISH
        "zh" -> Language.CHINESE_SIMPLIFIED
        else -> Language.ENGLISH
    }

/** The tag the core speaks a language with, which is the voice the engine is asked for. */
internal fun Language.spokenTag(): String =
    when (this) {
        Language.ENGLISH -> "en"
        Language.PORTUGUESE_BRAZIL -> "pt-BR"
        Language.SPANISH -> "es"
        Language.CHINESE_SIMPLIFIED -> "zh-CN"
    }
