package dev.trinity.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelMemoryTest {
    private val mib = 1024L * 1024L

    private fun custom(declared: Long = 0, installed: Long = 0, stated: Int = 0) =
        ModelMemory.estimatedRamMb(true, true, stated, declared, installed)

    @Test fun omittedDeclaredSizeUsesActualOversizedFile() {
        assertEquals(10950L, custom(installed = 8192 * mib))
    }

    @Test fun usesLargerOfActualAndDeclaredLength() {
        assertEquals(1600L, custom(1000 * mib, 500 * mib))
        assertEquals(1600L, custom(500 * mib, 1000 * mib))
    }

    @Test fun absentOrInvalidLengthsAreUnknownEvenWithStaleRamEstimate() {
        for (declared in listOf(0L, -1L, Long.MIN_VALUE)) {
            for (installed in listOf(0L, -1L, Long.MIN_VALUE)) {
                assertNull(custom(declared, installed, stated = 900))
            }
        }
    }

    @Test fun onePositiveLengthCanEstablishEstimate() {
        assertEquals(313L, custom(-1, 10 * mib))
        assertEquals(313L, custom(10 * mib, -1))
    }

    @Test fun enormousSizeDoesNotOverflowAndDisplayEstimateSaturates() {
        val estimate = custom(Long.MAX_VALUE)!!
        assertTrue(estimate > Int.MAX_VALUE)
        assertEquals(11434920929171L, estimate)
        assertEquals(Int.MAX_VALUE, ModelMemory.catalogRamMb(estimate))
        assertEquals(estimate, custom(installed = Long.MAX_VALUE))
    }

    @Test fun knownCatalogEstimateIsUnchanged() {
        assertEquals(1700L, ModelMemory.estimatedRamMb(false, true, 1700, Long.MAX_VALUE, 0))
        assertEquals(200L, ModelMemory.estimatedRamMb(false, false, 200, 0, 0))
        assertNull(ModelMemory.estimatedRamMb(false, true, 0, 1000 * mib, 0))
        assertNull(ModelMemory.estimatedRamMb(false, true, -1, 1000 * mib, 0))
    }

    @Test fun roundsFractionalMibUpInsteadOfUnderestimating() {
        assertEquals(301L, custom(1))
        assertEquals(302L, custom(mib))
        assertEquals(313L, custom(10 * mib))
        assertEquals(314L, custom(10 * mib + 1))
    }

    @Test fun neverReducesStatedRamRequirement() {
        assertEquals(5000L, custom(mib, stated = 5000))
        assertEquals(302L, custom(mib, stated = -1))
    }

    @Test fun unknownDisplayEstimateRemainsUnknown() {
        assertEquals(0, ModelMemory.catalogRamMb(null))
        assertEquals(1700, ModelMemory.catalogRamMb(1700))
    }
}
