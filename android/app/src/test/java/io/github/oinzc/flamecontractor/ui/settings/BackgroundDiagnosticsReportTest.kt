package io.github.oinzc.flamecontractor.ui.settings

import io.github.oinzc.flamecontractor.core.diagnostics.*
import io.github.oinzc.flamecontractor.execution.ExecJson
import io.github.oinzc.flamecontractor.scheduler.WakeSelfTestStatus
import org.junit.Assert.*
import org.junit.Test

class BackgroundDiagnosticsReportTest {
    @Test fun sensitiveNumbersAndQuotedStringsCannotCorruptJsonSyntaxOrSchema() {
        val report = SanitizedDiagnosticsBuilder.build(raw().copy(
            systemDiagnostics = SystemBackgroundDiagnostics(1_798_000_000_000, true, "ACTIVE", false, emptyList()),
            safetyNetHeartbeat = SafetyNetHeartbeatSnapshot(lastStartedAtEpochMs = 1_798_000_000_000),
            extraRawStrings = listOf("1798000000000", "true", "wasForceStoppedOnLastStart"),
        ))
        val parsed = ExecJson.parseObject(report.jsonReport)
        val system = parsed["systemDiagnostics"] as Map<*, *>
        assertTrue(system.containsKey("wasForceStoppedOnLastStart"))
        assertEquals(true, system["backgroundRestricted"])
        assertNull(system["collectedAtEpochMs"])
        assertFalse(report.jsonReport.contains("1798000000000"))
    }
    private fun raw() = RawDiagnosticsContext(appVersionName = "0.9.7", appVersionCode = 97,
        androidSdkInt = 35, androidRelease = "15", selectorDigest = "123456abcdef", hasSelectorOverrides = false)

    @Test fun extendedReportsRemainValidJsonAndKeepLongSchemaKeys() {
        val report = SanitizedDiagnosticsBuilder.build(raw().copy(
            systemDiagnostics = SystemBackgroundDiagnostics(1_798_000_000_000, true, "RARE", false,
                listOf(SanitizedProcessExitRecord(1_797_000_000_000, "USER_REQUESTED", "CACHED"))),
            safetyNetHeartbeat = SafetyNetHeartbeatSnapshot(1_796_000_000_000, 1_798_000_000_000,
                1_798_000_001_000, 3, 97, "ok", 18),
            wakeSelfTestSummary = "PASSED_COLD_START", autostartDetectionSource = "manual",
            backgroundPopupDetectedBySystem = false,
        ))
        val json = ExecJson.parseObject(report.jsonReport)
        val system = json["systemDiagnostics"] as Map<*, *>
        assertEquals(true, system["backgroundRestricted"])
        assertEquals(false, system["wasForceStoppedOnLastStart"])
        assertEquals("RARE", system["appStandbyBucket"])
        val heartbeat = json["safetyNetHeartbeat"] as Map<*, *>
        assertEquals(1_796_000_000_000L, (heartbeat["previousStartedAtEpochMs"] as Number).toLong())
        assertEquals("PASSED_COLD_START", json["wakeSelfTestSummary"])
        assertEquals(false, json["backgroundPopupDetectedBySystem"])
        assertFalse(report.jsonReport.contains("[REDACTED_TOKEN]"))
        assertTrue(report.textReport.contains("backgroundRestricted: true"))
        assertTrue(report.textReport.contains("previousStartedAtEpochMs"))
    }

    @Test fun maliciousNewStringsAreRejectedAndProcessHistoryIsCapped() {
        val attack = "Cookie=sessionid=secret; 昵称 UID description stacktrace process.name https://api.day.app/privatekey"
        val report = SanitizedDiagnosticsBuilder.build(raw().copy(
            systemDiagnostics = SystemBackgroundDiagnostics(0, null, attack, null,
                List(8) { SanitizedProcessExitRecord(it.toLong(), attack, attack) }),
            safetyNetHeartbeat = SafetyNetHeartbeatSnapshot(lastOutcome = attack),
            wakeSelfTestSummary = attack, autostartDetectionSource = attack,
        ))
        val json = ExecJson.parseObject(report.jsonReport)
        val system = json["systemDiagnostics"] as Map<*, *>
        assertEquals("UNKNOWN", system["appStandbyBucket"])
        assertEquals(5, (system["recentProcessExits"] as List<*>).size)
        for (secret in listOf("secret", "昵称", "UID", "description", "stacktrace", "process.name", "privatekey")) {
            assertFalse(secret, report.textReport.contains(secret))
            assertFalse(secret, report.jsonReport.contains(secret))
        }
    }

    @Test fun allSystemDiagnosticEnumsAndSelfTestStatusesSurviveRedactionWithoutCorruption() {
        for (status in WakeSelfTestStatus.entries) {
            val report = SanitizedDiagnosticsBuilder.build(raw().copy(wakeSelfTestSummary = status.name))
            val json = ExecJson.parseObject(report.jsonReport)
            assertEquals(status.name, json["wakeSelfTestSummary"])
            assertTrue(status.name, report.textReport.contains(status.name))
            assertFalse("Unexpected redaction for ${status.name}", report.jsonReport.contains("[REDACTED_TOKEN]"))
            assertFalse("Unexpected redaction in text for ${status.name}", report.textReport.contains("[REDACTED_TOKEN]"))
        }
        for (reason in SystemBackgroundDiagnosticsCollector.VALID_EXIT_REASONS) {
            val report = SanitizedDiagnosticsBuilder.build(raw().copy(
                systemDiagnostics = SystemBackgroundDiagnostics(
                    collectedAtEpochMs = 1_798_000_000_000,
                    isBackgroundRestricted = false,
                    appStandbyBucket = "WORKING_SET",
                    wasForceStoppedOnLastStart = false,
                    recentProcessExits = listOf(SanitizedProcessExitRecord(1_797_000_000_000, reason, "FOREGROUND_SERVICE")),
                ),
            ))
            val json = ExecJson.parseObject(report.jsonReport)
            val system = json["systemDiagnostics"] as Map<*, *>
            val exit = (system["recentProcessExits"] as List<*>).single() as Map<*, *>
            assertEquals(reason, exit["reason"])
            assertTrue(reason, report.textReport.contains(reason))
            assertFalse("Unexpected redaction for $reason", report.jsonReport.contains("[REDACTED_TOKEN]"))
        }
        for (importance in SystemBackgroundDiagnosticsCollector.VALID_IMPORTANCES) {
            val report = SanitizedDiagnosticsBuilder.build(raw().copy(
                systemDiagnostics = SystemBackgroundDiagnostics(
                    collectedAtEpochMs = 1_798_000_000_000,
                    isBackgroundRestricted = false,
                    appStandbyBucket = "ACTIVE",
                    wasForceStoppedOnLastStart = false,
                    recentProcessExits = listOf(SanitizedProcessExitRecord(1_797_000_000_000, "EXCESSIVE_RESOURCE_USAGE", importance)),
                ),
            ))
            val json = ExecJson.parseObject(report.jsonReport)
            val system = json["systemDiagnostics"] as Map<*, *>
            val exit = (system["recentProcessExits"] as List<*>).single() as Map<*, *>
            assertEquals(importance, exit["importance"])
            assertEquals("EXCESSIVE_RESOURCE_USAGE", exit["reason"])
        }
        for (bucket in SystemBackgroundDiagnosticsCollector.VALID_STANDBY_BUCKETS) {
            val report = SanitizedDiagnosticsBuilder.build(raw().copy(
                systemDiagnostics = SystemBackgroundDiagnostics(
                    collectedAtEpochMs = 1_798_000_000_000,
                    isBackgroundRestricted = false,
                    appStandbyBucket = bucket,
                    wasForceStoppedOnLastStart = false,
                    recentProcessExits = emptyList(),
                ),
            ))
            val json = ExecJson.parseObject(report.jsonReport)
            val system = json["systemDiagnostics"] as Map<*, *>
            assertEquals(bucket, system["appStandbyBucket"])
        }
    }
}
