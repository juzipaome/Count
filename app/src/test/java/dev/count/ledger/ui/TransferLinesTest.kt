package dev.count.ledger.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TransferLinesTest {
    @Test fun bothAccountsUseAllSpaceAfterTime() {
        assertEquals(TransferLines.INLINE, transferLines(260, 40, 145, 75))
        assertEquals(TransferLines.INLINE, transferLines(260, 40, 75, 145))
    }

    @Test fun keepRouteTogetherWhenTimeWouldCrowdItOut() {
        assertEquals(TransferLines.ROUTE_BELOW, transferLines(259, 40, 145, 75))
        assertEquals(TransferLines.ROUTE_BELOW, transferLines(220, 105, 145, 75))
    }

    @Test fun wrapDestinationWithItsArrowWhenRouteCannotFit() {
        assertEquals(TransferLines.TARGET_BELOW, transferLines(185, 40, 145, 75))
    }

    @Test fun longDateAndNarrowSelectionModeCanStackBothAccounts() {
        assertEquals(TransferLines.STACKED, transferLines(184, 40, 145, 75))
        assertEquals(TransferLines.STACKED, transferLines(150, 130, 150, 154))
    }
}
