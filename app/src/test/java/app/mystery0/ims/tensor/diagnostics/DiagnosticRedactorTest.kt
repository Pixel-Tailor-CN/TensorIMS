package app.mystery0.ims.tensor.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader
import java.io.StringWriter

class DiagnosticRedactorTest {
    @Test
    fun redactsSensitiveKeysWhilePreservingTroubleshootingContext() {
        val line = "mPhoneId=0 subId=2 imei=861234567890123 imsi=460001234567890 iccid=89860012345678901234 " +
            "mNumber=+8613800138000 mIccId=8986019876543210987 subscriberId=460019876543210 mCid=12345678 latitude=31.2304"

        val redacted = DiagnosticRedactor.redactLine(line)

        assertFalse(redacted.text.contains("861234567890123"))
        assertFalse(redacted.text.contains("1234567890"))
        assertFalse(redacted.text.contains("13800138000"))
        assertFalse(redacted.text.contains("9876543210"))
        assertFalse(redacted.text.contains("12345678"))
        assertFalse(redacted.text.contains("31.2304"))
        assertTrue(redacted.text.contains("subId=2"))
        assertTrue(redacted.text.contains("46000***"))
        assertTrue(redacted.text.contains("898600***"))
        assertTrue(redacted.text.contains("46001***"))
        assertTrue(redacted.replacements >= 8)
    }

    @Test
    fun redactsAospTelephonyDumpAndRadioLogFieldVariants() {
        val line = "CellIdentityLte:{ mCi=26843545 mLac=12345 mLatitude=39.9042 mLongitude=116.4074 } " +
            "SubscriptionInfo:{ cardString=89860098765432101234 number=13912345678 } " +
            "mImei=860123456789012 mImeiSv=01 mImsi=460021234567890 mEid=89049032005008882600012345678901 " +
            "P-Associated-URI: <tel:13800138000> Authorization: Digest username=\"460021234567890@ims.mnc002.mcc460.3gppnetwork.org\""

        val redacted = DiagnosticRedactor.redactLine(line)

        assertFalse(redacted.text.contains("26843545"))
        assertFalse(redacted.text.contains("12345 "))
        assertFalse(redacted.text.contains("39.9042"))
        assertFalse(redacted.text.contains("116.4074"))
        assertFalse(redacted.text.contains("98765432101234"))
        assertFalse(redacted.text.contains("13912345678"))
        assertFalse(redacted.text.contains("860123456789012"))
        assertFalse(redacted.text.contains("1234567890"))
        assertFalse(redacted.text.contains("89049032005008882600012345678901"))
        assertFalse(redacted.text.contains("13800138000"))
        assertTrue(redacted.text.contains("898600***"))
        assertTrue(redacted.text.contains("46002***"))
        assertTrue(redacted.text.contains("@ims.mnc002.mcc460.3gppnetwork.org"))
        assertTrue(redacted.replacements >= 11)
    }

    @Test
    fun redactsIpAddressesLaunchArgsAndExtraPhoneFieldsWithoutBreakingSystemMasks() {
        val line = "12-03 15:37:24.592 LinkAddresses:[10.194.167.146/24, 2408:8568:320:7324:18ed:a033:a05c:f5b0/64, 127.0.0.1, ::1, 0.0.0.0] " +
            "mCi=[****] mPci=[****] numberFromCarrier=13800138000 numberFromIms=+8613900139000 numberFromTs43=13700137000 " +
            "version=4.0.5.r258.35e49ab4"
        val redacted = DiagnosticRedactor.redactLine(line)

        assertFalse(redacted.text.contains("10.194.167.146"))
        assertFalse(redacted.text.contains("2408:8568"))
        assertFalse(redacted.text.contains("13800138000"))
        assertFalse(redacted.text.contains("13900139000"))
        assertFalse(redacted.text.contains("13700137000"))
        assertTrue(redacted.text.contains("15:37:24.592"))
        assertTrue(redacted.text.contains("127.0.0.1"))
        assertTrue(redacted.text.contains("::1"))
        assertTrue(redacted.text.contains("0.0.0.0"))
        assertTrue(redacted.text.contains("mCi=[****] mPci=[****]"))
        assertTrue(redacted.text.contains("version=4.0.5.r258.35e49ab4"))

        val launchLine = "adbd: shell: /system/bin/app_process app.mystery0.ims.tensor.embedded.EmbeddedServerMain secret-challenge-123"
        val launchRedacted = DiagnosticRedactor.redactLine(launchLine)
        assertFalse(launchRedacted.text.contains("secret-challenge-123"))
        assertTrue(launchRedacted.text.contains("EmbeddedServerMain <REDACTED_ARGS>"))
    }

    @Test
    fun redactsSipUriUserWhilePreservingCarrierDomain() {
        val line = "REGISTER sip:460001234567890@ims.mnc000.mcc460.3gppnetwork.org SIP/2.0 -> 403 Forbidden"

        val redacted = DiagnosticRedactor.redactLine(line)

        assertEquals(
            "REGISTER sip:<REDACTED_USER>@ims.mnc000.mcc460.3gppnetwork.org SIP/2.0 -> 403 Forbidden",
            redacted.text,
        )
        assertEquals(1, redacted.replacements)
    }

    @Test
    fun preservesCarrierConfigKeysNetworkCodesAndErrorCodes() {
        val line = "carrier_nr_availabilities_int_array=[1, 2] mcc=460 mnc=00 registrationTech=3 SIP/2.0 503 Service Unavailable"

        val redacted = DiagnosticRedactor.redactLine(line)

        assertEquals(line, redacted.text)
        assertEquals(0, redacted.replacements)
    }

    @Test
    fun redactStreamTruncatesAtMaxBytes() {
        val input = (1..200).joinToString("\n") { "line-$it carrier_volte_available_bool=true" }
        val output = StringWriter()

        val stats = DiagnosticRedactor.redactStream(StringReader(input), output, maxOutputBytes = 512)

        assertTrue(stats.truncated)
        assertTrue(output.toString().contains("[TRUNCATED]"))
        assertTrue(output.toString().toByteArray().size <= 540)
    }
}
