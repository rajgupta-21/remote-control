package dev.remotecontrol.state

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionTitleTest {
    @Test fun blankNameNeedsNothing() = assertEquals(TitlePlan.None, titlePlan("  ", daemonTakesTitle = true))
    @Test fun newDaemonGetsTheNameInTheCreateRequest() = assertEquals(TitlePlan.InRequest("Fix login"), titlePlan(" Fix login ", daemonTakesTitle = true))
    @Test fun olderDaemonIsRenamedRightAfter() = assertEquals(TitlePlan.RenameAfter("Fix login"), titlePlan("Fix login", daemonTakesTitle = false))
}
