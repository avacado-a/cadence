package com.cadence.music.data.repo

import com.cadence.music.data.model.CadenceSettings
import com.cadence.music.data.model.DataCapAction
import com.cadence.music.data.model.DataCapPeriod
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DataCapEvaluatorTest {
    @Test
    fun detectsWarningAndCapExceeded() {
        val settings = CadenceSettings(
            cellularCapPeriod = DataCapPeriod.DAILY,
            cellularCapMb = 100L,
            cellularCapWarnPercent = 80,
            cellularCapAction = DataCapAction.PAUSE_STREAMING,
        )
        val under = DataCapEvaluator.evaluate(50L * 1024L * 1024L, settings)
        assertTrue(under.isCapEnabled)
        assertFalse(under.isWarningReached)
        assertFalse(under.isCapExceeded)

        val warn = DataCapEvaluator.evaluate(85L * 1024L * 1024L, settings)
        assertTrue(warn.isWarningReached)
        assertFalse(warn.isCapExceeded)

        val over = DataCapEvaluator.evaluate(105L * 1024L * 1024L, settings)
        assertTrue(over.isWarningReached)
        assertTrue(over.isCapExceeded)
    }
}
