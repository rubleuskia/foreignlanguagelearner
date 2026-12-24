package com.rubleuskia.foreignlanguagelearner.data.translation

import com.google.mlkit.common.MlKitException
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/**
 * ML Kit Translation behind [OnDeviceTranslator] (`docs/ANDROID_IMPLEMENTATION_PLAN.md` 4.1). A pair is `INSTALLED`
 * when both language packs are on the device (English is built in and pivots every pair), `SUPPORTED` when ML Kit
 * knows both languages but a pack is missing, `UNSUPPORTED` otherwise. Nothing here downloads on its own: the
 * Dictionary shows its own download screen and calls [downloadModel] on the user's action.
 */
class MlKitTranslator(
    manager: () -> RemoteModelManager = { RemoteModelManager.getInstance() },
) : OnDeviceTranslator {
    /** ML Kit is touched on the first use, not when the profile opens: the translator exists before any pair is needed. */
    private val modelManager: RemoteModelManager by lazy(manager)

    override suspend fun availability(sourceLanguage: String, targetLanguage: String): LanguageAvailability {
        val source = language(sourceLanguage) ?: return LanguageAvailability.UNSUPPORTED
        val target = language(targetLanguage) ?: return LanguageAvailability.UNSUPPORTED
        return try {
            val installed = listOf(source, target).all { isInstalled(it) }
            if (installed) LanguageAvailability.INSTALLED else LanguageAvailability.SUPPORTED
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            throw unavailable(error)
        }
    }

    override suspend fun translate(text: String, sourceLanguage: String, targetLanguage: String): String {
        val source = language(sourceLanguage)
        val target = language(targetLanguage)
        if (source == null || target == null) {
            throw TranslationUnavailable(
                TranslationUnavailable.Reason.UNSUPPORTED_PAIR,
            )
        }
        val translator = Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(source).setTargetLanguage(target).build(),
        )
        try {
            if (!listOf(source, target).all { isInstalled(it) }) {
                throw TranslationUnavailable(TranslationUnavailable.Reason.MODEL_MISSING)
            }
            val translated = SwiftText.trimWhitespaceAndNewlines(translator.translate(text).await())
            if (translated.isEmpty()) throw TranslationUnavailable(TranslationUnavailable.Reason.EMPTY_RESULT)
            return translated
        } catch (error: CancellationException) {
            throw error
        } catch (error: TranslationUnavailable) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            throw unavailable(error)
        } finally {
            translator.close()
        }
    }

    override suspend fun downloadModel(sourceLanguage: String, targetLanguage: String, allowCellular: Boolean) {
        val source = language(sourceLanguage)
        val target = language(targetLanguage)
        if (source == null || target == null) {
            throw TranslationUnavailable(
                TranslationUnavailable.Reason.UNSUPPORTED_PAIR,
            )
        }
        val conditions = DownloadConditions.Builder().apply { if (!allowCellular) requireWifi() }.build()
        try {
            for (language in listOf(source, target)) {
                if (language == TranslateLanguage.ENGLISH) continue
                modelManager.download(TranslateRemoteModel.Builder(language).build(), conditions).await()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            throw unavailable(error)
        }
    }

    private suspend fun isInstalled(language: String): Boolean =
        language == TranslateLanguage.ENGLISH ||
            modelManager.isModelDownloaded(TranslateRemoteModel.Builder(language).build()).await()

    private fun language(code: String): String? = TranslateLanguage.fromLanguageTag(SourceLanguage.canonical(code))

    private fun unavailable(error: Exception): TranslationUnavailable {
        val reason = when ((error as? MlKitException)?.errorCode) {
            MlKitException.UNAVAILABLE, MlKitException.NETWORK_ISSUE -> TranslationUnavailable.Reason.NETWORK
            MlKitException.NOT_FOUND -> TranslationUnavailable.Reason.MODEL_MISSING
            null -> if (error.isMissingPlayServices()) {
                TranslationUnavailable.Reason.PLAY_SERVICES_UNAVAILABLE
            } else {
                TranslationUnavailable.Reason.FAILED
            }
            else -> TranslationUnavailable.Reason.FAILED
        }
        return TranslationUnavailable(reason, error.message, error)
    }

    private fun Exception.isMissingPlayServices(): Boolean =
        this is IllegalStateException && message?.contains("Google Play", ignoreCase = true) == true
}
