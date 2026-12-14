package com.example.autobot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class RectZone(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("left", left)
        put("top", top)
        put("width", width)
        put("height", height)
    }

    companion object {
        fun fromJson(obj: JSONObject): RectZone = RectZone(
            left = obj.getInt("left"),
            top = obj.getInt("top"),
            width = obj.getInt("width"),
            height = obj.getInt("height")
        )
    }
}

data class DetectionRule(
    val id: String,
    val templatePath: String,
    val zone: RectZone,
    val threshold: Double = 0.70
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("templatePath", templatePath)
        put("zone", zone.toJson())
        put("threshold", threshold)
    }

    companion object {
        fun fromJson(obj: JSONObject): DetectionRule = DetectionRule(
            id = obj.getString("id"),
            templatePath = obj.getString("templatePath"),
            zone = RectZone.fromJson(obj.getJSONObject("zone")),
            threshold = obj.optDouble("threshold", 0.70)
        )
    }
}

class RuleStorage(private val context: Context) {

    private val storageDir: File by lazy {
        File(context.filesDir, "rules").apply { mkdirs() }
    }

    private val rulesFile: File
        get() = File(storageDir, "rules.json")

    fun saveTemplateBitmap(ruleId: String, bitmap: Bitmap): String {
        val file = File(storageDir, "$ruleId.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        return file.absolutePath
    }

    fun loadTemplateBitmap(rule: DetectionRule): Bitmap? {
        val file = File(rule.templatePath)
        if (!file.exists()) return null
        return BitmapFactory.decodeFile(file.absolutePath)
    }

    fun getAllRules(): List<DetectionRule> {
        if (!rulesFile.exists()) return emptyList()
        val content = rulesFile.readText()
        if (content.isBlank()) return emptyList()
        val array = JSONArray(content)
        val result = mutableListOf<DetectionRule>()
        for (i in 0 until array.length()) {
            result.add(DetectionRule.fromJson(array.getJSONObject(i)))
        }
        return result
    }

    fun addRule(rule: DetectionRule) {
        val updated = getAllRules().toMutableList().apply { add(rule) }
        val array = JSONArray()
        updated.forEach { array.put(it.toJson()) }
        rulesFile.writeText(array.toString(2))
    }
}
