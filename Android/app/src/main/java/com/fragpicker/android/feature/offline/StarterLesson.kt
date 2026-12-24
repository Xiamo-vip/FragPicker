package com.fragpicker.android.feature.offline

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** A local-only lesson shipped in the APK. Open on Dispatchers.IO, like OfflineLibrary. */
internal object StarterLesson {
    // Never resolve this address. OfflineLibrary uses it solely to namespace its Room DB and files.
    private const val BASE = "https://starter.fragpicker.invalid/lessons/float"
    private const val PACKAGE = 1L
    private const val TOPIC = 1L
    private const val VIDEO = 1L
    private const val SEGMENT = 1L
    private const val REVISION = 1L
    private const val TITLE = "为什么 0.1 + 0.2 不等于 0.3？"
    private const val STEP_MS = 8_000L
    private const val CODEC = "CPU_MP4_CLIP_V1"
    // Fixed package metadata, not the time the user opened the lesson.
    private const val BUILT_AT = "2026-12-12T00:00:00Z"

    // Hand-authored captions for the silent lesson, in source time order.
    private val captions = listOf(
        "0.1 + 0.2 → 0.30000000000000004\n在 Python 中，直接用 == 和 0.3 比较，结果是 False。",
        "format(0.1, '.17f') → '0.10000000000000001'\n0.1 的二进制表示无限循环，浮点数只能存有限位，所以会舍入。",
        "math.isclose(0.1 + 0.2, 0.3) → True\n先用 import math 导入模块。误差在允许范围内，就返回 True。",
        "Decimal('0.1') + Decimal('0.2') → Decimal('0.3')\n用 from decimal import Decimal 导入。计算金额时，从字符串构造数值，避免先转成浮点数。"
    )
    private val durationMs = captions.size * STEP_MS

    fun open(context: Context): OfflineLibrary {
        val mp4 = context.assets.open("lesson/float.mp4").use { it.readBytes() }
        val videoSha = offHash(mp4)
        val knowledge = knowledge(videoSha)
        val fingerprint = offHash(knowledge.toString().toByteArray())
        val clip = clipIdentity(videoSha)
            .put("sourceStartMs", 0).put("sourceEndMs", durationMs).put("durationMs", durationMs)
            .put("resourceSha256", videoSha).put("assetPath", "resources/$videoSha")
        val document = JSONObject()
            .put("version", OFFLINE_CLIP_VERSION).put("reviewSyncVersion", OFFLINE_REVIEW_VERSION)
            .put("builtAt", BUILT_AT).put("sourceFingerprint", fingerprint)
            .put("timeZone", "UTC").put("timeUnits", "milliseconds")
            .put("meaning", "ORIGINAL_TRANSCRIPT_AND_OCR;INFERRED_CAPTIONS_SUMMARIES_RELATIONS;NO_MASTERY_CLAIM")
            .put("knowledge", knowledge).put("videoClips", JSONArray().put(clip))
            .put("reviewStates", JSONArray()).toString().toByteArray()
        val documentSha = offHash(document)
        val resources = JSONArray()
            .put(resource(documentSha, "DOCUMENT", "application/json", document.size))
            .put(resource(videoSha, "VIDEO_CLIP", "video/mp4", mp4.size))
        val manifest = JSONObject()
            .put("version", OFFLINE_CLIP_VERSION).put("reviewSyncVersion", OFFLINE_REVIEW_VERSION)
            .put("packageId", PACKAGE).put("topicId", TOPIC).put("generatedAt", BUILT_AT)
            .put("includesImages", false).put("includesVideoClips", true)
            .put("inputFingerprint", fingerprint).put("documentSha256", documentSha)
            .put("totalBytes", document.size + mp4.size).put("resources", resources)
            .toString().toByteArray()
        val receipt = OfflineInstall(PACKAGE, TOPIC, REVISION, offHash(manifest), version = OFFLINE_CLIP_VERSION)

        // Package IDs are immutable within a library. Bump REVISION for a new asset or lesson schema;
        // it selects a fresh synthetic namespace without touching any signed-in user's data.
        val library = OfflineLibrary(context, owner = REVISION, base = BASE)
        library.install(receipt, manifest, expectedClips = listOf(SEGMENT)) { resource ->
            when (resource.sha) {
                documentSha -> document.inputStream()
                videoSha -> mp4.inputStream()
                else -> throw OfflineFailure("OFFLINE_RESOURCE_UNAVAILABLE")
            }
        }
        return library
    }

    private fun knowledge(videoSha: String): JSONObject {
        val transcript = JSONArray()
        captions.forEachIndexed { index, text ->
            transcript.put(JSONObject().put("ordinal", index).put("content", text)
                .put("start_ms", index * STEP_MS).put("end_ms", (index + 1) * STEP_MS))
        }
        val segment = JSONObject().put("id", SEGMENT).put("revision", REVISION)
            .put("start_ms", 0).put("end_ms", durationMs).put("note", "完整课程 · 手工标注")
        val video = JSONObject().put("id", VIDEO).put("sourceId", "urn:fragpicker:video:$VIDEO")
            .put("title", TITLE).put("transcript", transcript).put("segments", JSONArray().put(segment))
            .put("evidence", JSONArray()).put("cards", JSONArray()).put("frames", JSONArray())
            .put("concepts", JSONArray()).put("relations", JSONArray())
        val source = clipIdentity(videoSha)
            .put("startMs", 0).put("endMs", durationMs).put("segmentRevision", REVISION)
        return JSONObject().put("version", "PORTABLE_KNOWLEDGE_V1")
            .put("scope", "TOPIC").put("idScope", "SERVER_INSTANCE_LOCAL_IDS")
            .put("includesImages", false).put("timeZone", "UTC").put("timeUnits", "milliseconds")
            .put("selectionIds", JSONArray().put(TOPIC))
            .put("topics", JSONArray().put(JSONObject().put("id", TOPIC).put("name", TITLE)))
            .put("videos", JSONArray().put(video)).put("offlineClipSources", JSONArray().put(source))
    }

    private fun clipIdentity(sha: String) = JSONObject().put("fragmentId", VIDEO).put("segmentId", SEGMENT)
        .put("sourceSha256", sha).put("codecVersion", CODEC)

    private fun resource(sha: String, kind: String, mime: String, size: Int) = JSONObject()
        .put("sha256", sha).put("kind", kind).put("contentType", mime).put("sizeBytes", size)
}
