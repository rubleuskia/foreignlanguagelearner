package com.rubleuskia.foreignlanguagelearner.core.context

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.text.GraphemeBoundaries
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import java.util.UUID

/**
 * Builds the request a context analysis provider receives: the exact UTF-16 selection on grapheme
 * boundaries and a fragment of the surrounding text within the UTF-16 budget, reduced around the
 * selection when the context is longer.
 */
object ContextAnalysisRequestBuilder {
    data class Input(
        val requestID: UUID = UUID.randomUUID(),
        val subject: ContextAnalysisSubject,
        val revision: Int,
        val expectedSelectedText: String,
        val context: SelectionContext?,
        val sourceLanguage: String,
        val targetLanguage: String,
        val translationOnly: Boolean = false,
    )

    private class ValidatedSelection(val range: Utf16Range, val selectedText: String)

    private class Fragment(val text: String, val selectionLocationUTF16: Int, val wasReduced: Boolean)

    fun build(input: Input): ContextAnalysisRequest {
        val context = input.context ?: throw ContextAnalysisException(ContextAnalysisError.INVALID_CONTEXT)
        if (SwiftText.trimWhitespaceAndNewlines(input.sourceLanguage).isEmpty() ||
            SwiftText.trimWhitespaceAndNewlines(input.targetLanguage).isEmpty()
        ) {
            throw ContextAnalysisException(ContextAnalysisError.INVALID_LANGUAGE)
        }
        val validated = validatedSelection(context.text, context.selection)
        val maximum = if (input.translationOnly) {
            ContextAnalysisLimits.MAXIMUM_SENTENCE_UTF16
        } else {
            ContextAnalysisLimits.MAXIMUM_SELECTION_UTF16
        }
        if (validated.range.length > maximum) throw ContextAnalysisException(ContextAnalysisError.INPUT_TOO_LARGE)
        if (ContextAnalysisText.normalized(validated.selectedText) != ContextAnalysisText.normalized(input.expectedSelectedText)) {
            throw ContextAnalysisException(ContextAnalysisError.INVALID_CONTEXT)
        }
        val fragment = fragment(context.text, validated.range, ContextAnalysisLimits.MAXIMUM_CONTEXT_UTF16)
        return ContextAnalysisRequest(
            requestID = input.requestID,
            subject = input.subject,
            revision = input.revision,
            selectedText = validated.selectedText,
            contextFragment = fragment.text,
            selectionLocationUTF16 = fragment.selectionLocationUTF16,
            selectionLengthUTF16 = validated.range.length,
            contextWasReduced = fragment.wasReduced,
            sourceLanguage = input.sourceLanguage,
            targetLanguage = input.targetLanguage,
            translationOnly = input.translationOnly,
        )
    }

    fun reducing(
        request: ContextAnalysisRequest,
        maximumLengthUTF16: Int = ContextAnalysisLimits.RETRY_CONTEXT_UTF16,
    ): ContextAnalysisRequest {
        val range = Utf16Range(request.selectionLocationUTF16, request.selectionLengthUTF16)
        val validated = validatedSelection(request.contextFragment, range)
        if (validated.selectedText != request.selectedText) {
            throw ContextAnalysisException(
                ContextAnalysisError.INVALID_CONTEXT,
            )
        }
        val surroundingLength = request.contextFragment.length - request.selectionLengthUTF16
        val requestedLimit = maxOf(
            request.selectionLengthUTF16,
            minOf(maximumLengthUTF16, request.selectionLengthUTF16 + maxOf(0, surroundingLength / 2)),
        )
        val fragment = fragment(request.contextFragment, validated.range, requestedLimit)
        return request.copy(
            contextFragment = fragment.text,
            selectionLocationUTF16 = fragment.selectionLocationUTF16,
            contextWasReduced = request.contextWasReduced || fragment.wasReduced,
        )
    }

    private fun validatedSelection(text: String, range: Utf16Range): ValidatedSelection {
        val count = text.length
        val valid = range.location != Utf16Range.NOT_FOUND && range.location >= 0 && range.length > 0 &&
            range.location <= count && range.length <= count - range.location &&
            isCharacterBoundary(range.location, text) && isCharacterBoundary(range.end, text)
        if (!valid) throw ContextAnalysisException(ContextAnalysisError.INVALID_CONTEXT)
        return ValidatedSelection(range, range.substring(text))
    }

    /** A `String.Index` of Swift: the start of a grapheme cluster, or the end of the text. */
    private fun isCharacterBoundary(offset: Int, text: String): Boolean = GraphemeBoundaries.isBoundary(text, offset)

    private fun fragment(text: String, selection: Utf16Range, maximumLengthUTF16: Int): Fragment {
        val selectedLength = selection.length
        if (maximumLengthUTF16 < selectedLength) throw ContextAnalysisException(ContextAnalysisError.INPUT_TOO_LARGE)
        if (text.length <= maximumLengthUTF16) return Fragment(text, selection.location, wasReduced = false)

        val prefix = text.substring(0, selection.location)
        val selected = selection.substring(text)
        val suffix = text.substring(selection.end)
        val surroundingBudget = maximumLengthUTF16 - selectedLength
        var prefixBudget = minOf(prefix.length, surroundingBudget / 2)
        var suffixBudget = minOf(suffix.length, surroundingBudget - surroundingBudget / 2)
        var unused = surroundingBudget - prefixBudget - suffixBudget
        if (unused > 0) {
            val additionalPrefix = minOf(unused, prefix.length - prefixBudget)
            prefixBudget += additionalPrefix
            unused -= additionalPrefix
        }
        if (unused > 0) suffixBudget += minOf(unused, suffix.length - suffixBudget)

        val keptPrefix = suffixWithinBudget(prefix, prefixBudget)
        val keptSuffix = prefixWithinBudget(suffix, suffixBudget)
        val reduced = keptPrefix + selected + keptSuffix
        val newRange = Utf16Range(keptPrefix.length, selectedLength)
        validatedSelection(reduced, newRange)
        if (reduced.length > maximumLengthUTF16) throw ContextAnalysisException(ContextAnalysisError.INPUT_TOO_LARGE)
        return Fragment(reduced, newRange.location, wasReduced = true)
    }

    /** The longest run of whole grapheme clusters from the start that fits the UTF-16 budget. */
    private fun prefixWithinBudget(text: String, budget: Int): String {
        if (budget <= 0 || text.isEmpty()) return ""
        var end = 0
        while (end < text.length) {
            val next = GraphemeBoundaries.clusterEnd(text, end)
            if (next > budget) break
            end = next
        }
        return text.substring(0, end)
    }

    /** The longest run of whole grapheme clusters from the end that fits the UTF-16 budget. */
    private fun suffixWithinBudget(text: String, budget: Int): String {
        if (budget <= 0 || text.isEmpty()) return ""
        val starts = ArrayList<Int>()
        var index = 0
        while (index < text.length) {
            starts.add(index)
            index = GraphemeBoundaries.clusterEnd(text, index)
        }
        var start = text.length
        for (candidate in starts.asReversed()) {
            if (text.length - candidate > budget) break
            start = candidate
        }
        return text.substring(start)
    }
}
