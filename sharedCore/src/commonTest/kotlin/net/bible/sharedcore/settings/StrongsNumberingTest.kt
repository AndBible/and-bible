/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */
package net.bible.sharedcore.settings

import net.bible.sharedcore.platform.AppSettings
import kotlin.test.Test
import kotlin.test.assertEquals

class StrongsNumberingTest {
    /** Only the one string read is expected; every other call fails. */
    private class OneSetting(private val key: String, private val value: String?) : AppSettings {
        override fun getString(key: String, default: String?) = if (key == this.key) value ?: default else default
        override fun getLong(key: String, default: Long) = error(key)
        override fun getInt(key: String, default: Int) = error(key)
        override fun getBoolean(key: String, default: Boolean) = error(key)
        override fun getDouble(key: String, default: Double) = error(key)
        override fun getFloat(key: String, default: Float) = error(key)
        override fun setString(key: String, value: String?) = error(key)
        override fun setLong(key: String, value: Long?) = error(key)
        override fun setInt(key: String, value: Int?) = error(key)
        override fun setBoolean(key: String, value: Boolean?) = error(key)
        override fun setDouble(key: String, value: Double?) = error(key)
        override fun setFloat(key: String, value: Float?) = error(key)
    }

    private fun read(value: String?) = OneSetting("strongs_greek_numbering", value).strongsGreekNumbering()

    @Test fun aStoredChoiceIsRead() {
        val stored = listOf("AS_IN_BIBLE", "DICTIONARY_FORM", "BOTH")
        assertEquals(listOf(StrongsNumbering.AS_IN_BIBLE, StrongsNumbering.DICTIONARY_FORM, StrongsNumbering.BOTH), stored.map(::read))
    }

    @Test fun aMissingOrUnknownValueIsAsInTheBible() {
        for (value in listOf(null, "", "both", "LEMMA")) assertEquals(StrongsNumbering.AS_IN_BIBLE, read(value), "$value")
    }
}
