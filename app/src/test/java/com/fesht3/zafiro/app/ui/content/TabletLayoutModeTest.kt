package com.fesht3.zafiro.app.ui.content

import org.junit.Assert.assertEquals
import org.junit.Test

class TabletLayoutModeTest {

    @Test
    fun disabledAdaptiveLayoutAlwaysStaysPhone() {
        assertEquals(
            TabletLayoutMode.Phone,
            resolveTabletLayoutMode(
                adaptiveTabletLayout = false,
                floatingWindowAutoLayout = true,
                inMultiWindow = false,
                windowWidthDp = 1200f,
            ),
        )
    }

    @Test
    fun floatingWindowModeCanKeepPhoneLayoutOnResize() {
        assertEquals(
            TabletLayoutMode.Phone,
            resolveTabletLayoutMode(
                adaptiveTabletLayout = true,
                floatingWindowAutoLayout = false,
                inMultiWindow = true,
                windowWidthDp = 1000f,
            ),
        )
    }

    @Test
    fun floatingWindowAutoLayoutSwitchesByWidthBreakpoints() {
        assertEquals(
            TabletLayoutMode.Phone,
            resolveTabletLayoutMode(
                adaptiveTabletLayout = true,
                floatingWindowAutoLayout = true,
                inMultiWindow = true,
                windowWidthDp = 599f,
            ),
        )
        assertEquals(
            TabletLayoutMode.Rail,
            resolveTabletLayoutMode(
                adaptiveTabletLayout = true,
                floatingWindowAutoLayout = true,
                inMultiWindow = true,
                windowWidthDp = 600f,
            ),
        )
        assertEquals(
            TabletLayoutMode.Sidebar,
            resolveTabletLayoutMode(
                adaptiveTabletLayout = true,
                floatingWindowAutoLayout = true,
                inMultiWindow = false,
                windowWidthDp = 840f,
            ),
        )
    }
}
