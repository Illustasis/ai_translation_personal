package io.github.jpzh.mt

import io.github.jpzh.Prefs

object Translators {

    fun create(): Translator = when (Prefs.mtEngine) {
        "off" -> NoopTranslator
        "mlkit" -> MlKitTranslator()
        else -> LlmTranslator(
            url = Prefs.mtUrl.trim(),
            apiKey = Prefs.mtKey.trim(),
            model = Prefs.mtModel.trim()
        )
    }
}
