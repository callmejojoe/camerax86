package com.example.camerax86.settings

import android.content.SharedPreferences

/** Only what the stores use. Changes apply at once, which is enough here. */
class FakePreferences : SharedPreferences, SharedPreferences.Editor {
    val values = mutableMapOf<String, Any>()

    private fun set(key: String, value: Any?) = apply { if (value == null) values -= key else values[key] = value }

    override fun getString(key: String, default: String?) = values[key] as String? ?: default
    override fun getInt(key: String, default: Int) = values[key] as Int? ?: default
    override fun getBoolean(key: String, default: Boolean) = values[key] as Boolean? ?: default
    override fun getStringSet(key: String, default: Set<String>?) = default
    override fun getLong(key: String, default: Long) = default
    override fun getFloat(key: String, default: Float) = values[key] as Float? ?: default
    override fun getAll() = values
    override fun contains(key: String) = key in values
    override fun edit() = this
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit

    override fun putString(key: String, value: String?) = set(key, value)
    override fun putInt(key: String, value: Int) = set(key, value)
    override fun putBoolean(key: String, value: Boolean) = set(key, value)
    override fun putStringSet(key: String, value: Set<String>?) = set(key, value)
    override fun putLong(key: String, value: Long) = set(key, value)
    override fun putFloat(key: String, value: Float) = set(key, value)
    override fun remove(key: String) = set(key, null)
    override fun clear() = apply { values.clear() }
    override fun commit() = true
    override fun apply() = Unit
}
