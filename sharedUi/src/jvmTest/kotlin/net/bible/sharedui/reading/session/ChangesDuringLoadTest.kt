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

package net.bible.sharedui.reading.session

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals

class ChangesDuringLoadTest {
    /** #4376: otherwise the older note text would reach the page last. */
    @Test
    fun aChangeMadeWhileOlderOnesAreSentAgainFollowsThem() {
        val changes = ChangesDuringLoad(awaitingDelivery = { false })
        val sent = Collections.synchronizedList(mutableListOf<String>())
        val newerSent = CountDownLatch(1)
        var newer: Thread? = null
        changes.started("load")
        changes.send {
            if (sent.isNotEmpty()) {
                newer = thread { changes.send { sent += "newer"; newerSent.countDown() } }
                // Time for the newer change to get ahead, if nothing holds it back.
                newerSent.await(500, TimeUnit.MILLISECONDS)
            }
            sent += "older"
        }
        changes.resend()
        newer!!.join(10_000)
        assertEquals(listOf("older", "older", "newer"), sent.toList())
    }
}
