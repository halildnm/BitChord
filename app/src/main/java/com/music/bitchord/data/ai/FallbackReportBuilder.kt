package com.music.bitchord.data.ai

import com.music.bitchord.data.compactCount
import java.util.Locale

/**
 * Builds structured, readable fallback reports purely from verified open-source
 * grounding data (Wikipedia, MusicBrainz, YouTube Music) when no Gemini API key
 * is configured or the Gemini endpoint is temporarily unavailable/rate-limited.
 */
object FallbackReportBuilder {

    fun buildSongReport(
        cacheKey: String,
        facts: SongGroundingFacts,
        languageTag: String,
        nowMs: Long = System.currentTimeMillis(),
    ): SongAiReport {
        val tr = isTurkish(languageTag)
        val genres = (facts.artistGenres + facts.recordingInfo?.tags.orEmpty())
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.ROOT) }
        val primaryGenre = genres.firstOrNull()
            ?: if (tr) "Müzik" else "Music"
        val subgenres = genres.drop(1).take(3)
        val era = facts.releaseDate?.take(4) ?: facts.artistInfo?.activeYears

        val overview = buildString {
            val wiki = facts.wikipediaSong ?: facts.wikipediaArtist
            if (wiki != null) {
                append(wiki.extract.trim())
            } else if (tr) {
                append("\"${facts.song.title}\", ${facts.song.artist} tarafından seslendirilen")
                if (facts.album != null) append(" ve \"${facts.album}\" çalışmasında yer alan")
                append(" bir parçadır.")
                if (facts.releaseDate != null) append(" Yayın tarihi: ${facts.releaseDate}.")
            } else {
                append("\"${facts.song.title}\" is a track performed by ${facts.song.artist}")
                if (facts.album != null) append(", featured on \"${facts.album}\"")
                append(".")
                if (facts.releaseDate != null) append(" Release date: ${facts.releaseDate}.")
            }
        }

        val significance = buildString {
            val highlights = mutableListOf<String>()
            facts.views?.let { v ->
                val formatted = compactCount(v)
                highlights += if (tr) {
                    "YouTube üzerinde $formatted görüntülenme sayısına ulaşmıştır."
                } else {
                    "It has reached $formatted views on YouTube."
                }
            }
            if (facts.artistInfo?.countryOrArea != null) {
                highlights += if (tr) {
                    "Sanatçının (${facts.artistInfo.name}) ${facts.artistInfo.countryOrArea} çıkışlı müzik geçmişi içinde değerlendirilir."
                } else {
                    "It sits within ${facts.artistInfo.name}'s musical lineage from ${facts.artistInfo.countryOrArea}."
                }
            }
            if (facts.wikipediaSong != null) {
                highlights += if (tr) {
                    "Wikipedia'da bağımsız maddesi bulunması, parçanın kültür ve diskografi içindeki belirgin yerini gösterir."
                } else {
                    "Having a dedicated Wikipedia entry reflects the track's notable standing in music culture and the artist's catalogue."
                }
            }
            if (highlights.isEmpty()) {
                append(
                    if (tr) {
                        "Daha derin kültürel bağlam ve müzikal önem yorumu için Ayarlar'dan ücretsiz bir Google Gemini API anahtarı ekleyebilirsin."
                    } else {
                        "Add a free Google Gemini API key in Settings to unlock deeper historical, cultural, and artistic significance analysis."
                    },
                )
            } else {
                append(highlights.joinToString(" "))
            }
        }

        val musicalAnalysis = buildString {
            val details = mutableListOf<String>()
            if (facts.bpm != null || facts.musicKey != null) {
                val acoustic = listOfNotNull(
                    facts.bpm?.let { "~$it BPM" },
                    facts.musicKey?.let { if (tr) "Ton: $it" else "Key: $it" },
                ).joinToString(" · ")
                details += acoustic
            }
            if (facts.credits.isNotEmpty()) {
                val creditText = facts.credits.take(5).joinToString("; ") { "${it.role}: ${it.text}" }
                details += if (tr) "Künye: $creditText." else "Credits: $creditText."
            }
            if (genres.isNotEmpty()) {
                details += if (tr) {
                    "İlişkili tür etiketleri: ${genres.take(4).joinToString(", ")}."
                } else {
                    "Associated genre tags: ${genres.take(4).joinToString(", ")}."
                }
            }
            append(
                details.joinToString("\n").ifBlank {
                    if (tr) {
                        "Mevcut kaynaklarda detaylı prodüksiyon bilgisi bulunamadı; Gemini anahtarı eklendiğinde kapsamlı müzikal analiz üretilir."
                    } else {
                        "Detailed production notes were not found in public sources; add a Gemini key for full musical analysis."
                    }
                },
            )
        }

        val lyricalThemes = facts.lyricsExcerpt?.let {
            if (tr) {
                "Şarkı sözleri cihazda mevcut; tematik yapay zekâ analizi için Gemini API anahtarı eklediğinde sözlerin duygusal katmanları otomatik özetlenir."
            } else {
                "Lyrics are available on device; add a Gemini API key to generate a thematic breakdown of the lyrics."
            }
        }

        return SongAiReport(
            cacheKey = cacheKey,
            videoId = facts.song.videoId,
            title = facts.song.title,
            artist = facts.song.artist,
            languageTag = languageTag,
            generatedAtMs = nowMs,
            source = AiReportSource.FALLBACK,
            modelId = null,
            primaryGenre = primaryGenre,
            subgenres = subgenres,
            era = era,
            moodTags = emptyList(),
            overview = overview,
            significance = significance,
            musicalAnalysis = musicalAnalysis,
            lyricalThemes = lyricalThemes,
            similarVibe = emptyList(),
            sources = facts.sourceLabels().ifEmpty { listOf("BitChord") },
        )
    }

    fun buildArtistReport(
        cacheKey: String,
        facts: ArtistGroundingFacts,
        languageTag: String,
        nowMs: Long = System.currentTimeMillis(),
    ): ArtistAiReport {
        val tr = isTurkish(languageTag)
        val ctx = facts.context
        val genres = (facts.cachedGenres + facts.artistInfo?.genres.orEmpty())
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.ROOT) }
        val primaryGenre = genres.firstOrNull()
            ?: if (tr) "Müzik" else "Music"
        val subgenres = genres.drop(1).take(3)

        val overview = when {
            facts.wikipedia != null -> facts.wikipedia.extract.trim()
            !ctx.youtubeBio.isNullOrBlank() -> ctx.youtubeBio.trim()
            tr -> "${ctx.name}, BitChord üzerinde öne çıkan şarkıları ve yayınlarıyla yer alan bir sanatçıdır."
            else -> "${ctx.name} is a featured recording artist on BitChord."
        }

        val significance = buildString {
            val parts = mutableListOf<String>()
            ctx.monthlyListeners?.takeIf { it.isNotBlank() }?.let {
                parts += if (tr) "Aylık dinleyici: $it." else "Monthly listeners: $it."
            }
            ctx.subscriberCount?.takeIf { it.isNotBlank() }?.let {
                parts += if (tr) "YouTube abone sayısı: $it." else "YouTube subscribers: $it."
            }
            if (facts.artistInfo?.disambiguation != null) {
                parts += facts.artistInfo.disambiguation
            }
            if (parts.isEmpty()) {
                append(
                    if (tr) {
                        "Sanatçının müzik tarihindeki etkisi ve kapsamlı eleştirel analizi için Ayarlar'dan ücretsiz bir Google Gemini API anahtarı ekleyebilirsin."
                    } else {
                        "Add a free Google Gemini API key in Settings for a full critical analysis of this artist's influence and legacy."
                    },
                )
            } else {
                append(parts.joinToString(" "))
                append(
                    if (tr) {
                        " Daha derin bir etki ve tarihçe yorumu için Ayarlar'dan Gemini anahtarı ekleyebilirsin."
                    } else {
                        " Add a Gemini API key in Settings for deeper historical influence commentary."
                    },
                )
            }
        }

        val musicalStyle = buildString {
            if (genres.isNotEmpty()) {
                append(
                    if (tr) {
                        "Açık kaynak etiketlerine göre öne çıkan türler: ${genres.take(5).joinToString(", ")}."
                    } else {
                        "Genres reported by open-source metadata: ${genres.take(5).joinToString(", ")}."
                    },
                )
            }
            facts.artistInfo?.type?.let { type ->
                if (isNotEmpty()) append(" ")
                append(if (tr) "Yapı: $type." else "Act type: $type.")
            }
            if (isEmpty()) {
                append(
                    if (tr) {
                        "Üslup ve müzikal imza analizi için Gemini anahtarı eklenmesi önerilir."
                    } else {
                        "Add a Gemini key for detailed sonic and stylistic analysis."
                    },
                )
            }
        }

        val milestones = buildList {
            if (ctx.topSongs.isNotEmpty()) {
                val lead = ctx.topSongs.take(4).joinToString(", ")
                add(if (tr) "Öne çıkan parçalar: $lead" else "Standout songs: $lead")
            }
            if (ctx.albums.isNotEmpty()) {
                val lead = ctx.albums.take(4).joinToString(", ")
                add(if (tr) "Dikkat çeken yayınlar: $lead" else "Notable releases: $lead")
            }
            facts.artistInfo?.activeYears?.let { yrs ->
                add(if (tr) "Aktif dönem: $yrs" else "Active period: $yrs")
            }
        }

        return ArtistAiReport(
            cacheKey = cacheKey,
            browseId = ctx.browseId,
            artistName = ctx.name,
            languageTag = languageTag,
            generatedAtMs = nowMs,
            source = AiReportSource.FALLBACK,
            modelId = null,
            primaryGenre = primaryGenre,
            subgenres = subgenres,
            origin = facts.artistInfo?.countryOrArea,
            activeYears = facts.artistInfo?.activeYears,
            overview = overview,
            significance = significance,
            musicalStyle = musicalStyle,
            keyMilestones = milestones,
            funFacts = emptyList(),
            sources = facts.sourceLabels().ifEmpty { listOf("BitChord") },
        )
    }

    private fun isTurkish(languageTag: String): Boolean =
        languageTag.trim().lowercase(Locale.ROOT).startsWith("tr")
}
