package com.x7.privateai

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Skill(val id: String, val name: String, val hint: String, val prompt: String, val symbol: Symbol)

data class UserSkill(val id: String, var name: String, var prompt: String)

/** Built-in skills come from the shared engine so Android and iOS behave identically. */
object Skills {
    private fun symbol(id: String) = when (id) {
        "resumir" -> Symbol.Text
        "redactar" -> Symbol.Feather
        "traducir" -> Symbol.Arrow
        "codigo" -> Symbol.Model
        "ideas" -> Symbol.Idea
        else -> Symbol.Check
    }

    val builtIn: List<Skill> by lazy {
        Engine.skills().map { Skill(it[0], it[1], it[2], it[3], symbol(it[0])) }
    }
}

/** Local preferences: custom instructions and user-defined skills. */
class Preferences(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "preferences.json"))

    var instructions: String = ""
        private set
    val userSkills = mutableListOf<UserSkill>()

    fun load() {
        if (!file.baseFile.exists()) return
        val obj = JSONObject(String(file.readFully(), Charsets.UTF_8))
        instructions = obj.optString("instructions")
        userSkills.clear()
        val skills = obj.optJSONArray("skills") ?: JSONArray()
        for (i in 0 until skills.length()) {
            val item = skills.getJSONObject(i)
            userSkills.add(UserSkill(item.optString("id", UUID.randomUUID().toString()),
                item.optString("name"), item.optString("prompt")))
        }
    }

    fun save() {
        val obj = JSONObject().put("instructions", instructions)
        val skills = JSONArray()
        for (skill in userSkills) {
            skills.put(JSONObject().put("id", skill.id).put("name", skill.name).put("prompt", skill.prompt))
        }
        obj.put("skills", skills)
        val out = file.startWrite()
        try {
            out.write(obj.toString().toByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    fun setInstructions(value: String) {
        instructions = value.trim()
        save()
    }

    fun addUserSkill(name: String, prompt: String) {
        userSkills.add(UserSkill(UUID.randomUUID().toString(), name.trim(), prompt.trim()))
        save()
    }

    fun updateUserSkill(id: String, name: String, prompt: String) {
        userSkills.firstOrNull { it.id == id }?.let {
            it.name = name.trim()
            it.prompt = prompt.trim()
            save()
        }
    }

    fun removeUserSkill(id: String) {
        userSkills.removeAll { it.id == id }
        save()
    }
}
