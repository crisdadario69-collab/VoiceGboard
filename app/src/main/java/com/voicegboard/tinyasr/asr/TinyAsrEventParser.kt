package com.voicegboard.tinyasr.asr

import org.json.JSONArray
import org.json.JSONObject

data class TranscriptWord(
    val text: String,
    val join: Boolean
)

class TinyAsrTranscriptAccumulator {
    private val committed = mutableListOf<TranscriptWord>()
    private var openWords = emptyList<TranscriptWord>()
    private var tailWords = emptyList<TranscriptWord>()
    var sawEndOfUtterance: Boolean = false
        private set
    var hadAnyWords: Boolean = false
        private set

    fun applyEventsJson(json: String?) {
        if (json.isNullOrBlank()) return
        val arr = try {
            JSONArray(json)
        } catch (_: Exception) {
            return
        }
        for (i in 0 until arr.length()) {
            val ev = arr.optJSONObject(i) ?: continue
            when (ev.optString("type")) {
                "commit" -> {
                    val words = parseWords(ev.optJSONArray("words"))
                    if (words.isNotEmpty()) {
                        committed.addAll(words)
                        hadAnyWords = true
                    }
                    openWords = emptyList()
                    tailWords = emptyList()
                }
                "replace" -> {
                    val words = parseWords(ev.optJSONArray("words"))
                    committed.clear()
                    committed.addAll(words)
                    if (words.isNotEmpty()) hadAnyWords = true
                    openWords = emptyList()
                    tailWords = emptyList()
                }
                "partial" -> {
                    openWords = parseWords(ev.optJSONArray("open"))
                    tailWords = parseWords(ev.optJSONArray("tail"))
                    if (openWords.isNotEmpty() || tailWords.isNotEmpty()) {
                        hadAnyWords = true
                    }
                }
                "eou" -> {
                    val p = ev.optDouble("p", 0.0)
                    if (p > 0.5 && hadAnyWords) {
                        sawEndOfUtterance = true
                    }
                }
            }
        }
    }

    fun committedText(): String = joinWords(committed)

    fun partialText(): String {
        val combined = ArrayList<TranscriptWord>(openWords.size + tailWords.size)
        combined.addAll(openWords)
        combined.addAll(tailWords)
        return joinWords(combined)
    }

    fun fullFinalText(): String {
        val all = ArrayList<TranscriptWord>(committed.size + openWords.size + tailWords.size)
        all.addAll(committed)
        all.addAll(openWords)
        all.addAll(tailWords)
        return joinWords(all).trim()
    }

    companion object {
        fun parseWords(arr: JSONArray?): List<TranscriptWord> {
            if (arr == null || arr.length() == 0) return emptyList()
            val out = ArrayList<TranscriptWord>(arr.length())
            for (i in 0 until arr.length()) {
                val obj: JSONObject = arr.optJSONObject(i) ?: continue
                val text = obj.optString("text", "")
                if (text.isEmpty()) continue
                val join = obj.optBoolean("join", false)
                out.add(TranscriptWord(text, join))
            }
            return out
        }

        fun joinWords(words: List<TranscriptWord>): String {
            if (words.isEmpty()) return ""
            val sb = StringBuilder(words.size * 6)
            for (w in words) {
                if (w.text.isEmpty()) continue
                val needSpace = sb.isNotEmpty() &&
                    !w.join &&
                    !sb.last().isWhitespace() &&
                    !w.text.first().isWhitespace()
                if (needSpace) sb.append(' ')
                sb.append(w.text)
            }
            return sb.toString()
        }

        fun parseFilePiecesJson(json: String?): String {
            if (json.isNullOrBlank()) return ""
            val outer = try {
                JSONArray(json)
            } catch (_: Exception) {
                return ""
            }
            val allWords = mutableListOf<TranscriptWord>()
            for (i in 0 until outer.length()) {
                val piece = outer.optJSONArray(i) ?: continue
                allWords.addAll(parseWords(piece))
            }
            return joinWords(allWords).trim()
        }
    }
}
