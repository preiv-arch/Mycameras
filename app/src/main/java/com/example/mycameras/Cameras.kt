package com.example.mycameras

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

data class Camera(val name: String, val url: String, val login: String, val password: String) {
    /** RTSP-адрес с подставленными логином и паролем. */
    fun streamUri(): Uri {
        val uri = Uri.parse(url.replace("{login}", Uri.encode(login))
            .replace("{password}", Uri.encode(password)))
        if (login.isEmpty()) return uri
        val host = uri.encodedAuthority?.substringAfterLast('@') ?: return uri
        val auth = Uri.encode(login) + ":" + Uri.encode(password) + "@" + host
        return uri.buildUpon().encodedAuthority(auth).build()
    }
}

object CameraStore {
    private fun prefs(c: Context) = c.getSharedPreferences("cameras", Context.MODE_PRIVATE)

    fun load(c: Context): MutableList<Camera> {
        val a = JSONArray(prefs(c).getString("list", "[]"))
        return MutableList(a.length()) {
            val o = a.getJSONObject(it)
            Camera(o.getString("name"), o.getString("url"), o.getString("login"), o.getString("password"))
        }
    }

    fun save(c: Context, list: List<Camera>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("name", it.name).put("url", it.url)
                .put("login", it.login).put("password", it.password))
        }
        prefs(c).edit().putString("list", a.toString()).apply()
    }
}
