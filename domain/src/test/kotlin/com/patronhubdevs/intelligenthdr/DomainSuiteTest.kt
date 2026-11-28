package com.patronhubdevs.intelligenthdr

import org.junit.Assert.assertEquals
import org.junit.Test

/** Gradle entry points for the pure-logic suites (the same code is also run standalone by scripts/run_jvm_checks.sh). */
class DomainSuiteTest {
    @Test fun capabilityPolicyAndBracketPlanner() = assertEquals("failed checks", 0, runPureLogicTests())
    @Test fun processingQueueStateMachine() = assertEquals("failed checks", 0, runQueueTests())
    @Test fun capturePlannerSettingsAndBudget() = assertEquals("failed checks", 0, runPlannerTests())
    @Test fun releaseIntegrityManifestAndStatuses() = assertEquals("failed checks", 0, runIntegrityTests())
    @Test fun aboutIdentityLinksAndChangelog() = assertEquals("failed checks", 0, runAboutTests())
    @Test fun hdrMemoryBudgetAndFallbacks() = assertEquals("failed checks", 0, runMemoryBudgetTests())
}
