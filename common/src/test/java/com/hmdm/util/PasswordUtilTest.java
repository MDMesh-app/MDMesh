package com.hmdm.util;

import at.favre.lib.crypto.bcrypt.BCrypt;
import org.junit.Test;

import java.lang.reflect.Field;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Stored password formats: bcrypt (what is written now) and the legacy salted SHA-1 (still accepted), plus the
 * SecureRandom provenance of the token generators. The source-level guard against weak generators anywhere in
 * production code is {@link WeakRandomGuardTest}; this test pins the runtime type of the two fields it allow-lists.
 */
public class PasswordUtilTest {

    /** MD5("password"), as the console sends it. */
    private static final String MD5 = "5F4DCC3B5AA765D61D8327DEB882CF99";
    private static final String OTHER_MD5 = "0123456789ABCDEF0123456789ABCDEF";

    /** What 0.4.x stored: SHA-1(input + "5YdSYHyg2U"), computed here independently of PasswordUtil. */
    private static String legacy(String input) {
        return CryptoUtil.getSHA1String(input + "5YdSYHyg2U");
    }

    private static String repeat(char c, int n) {
        char[] a = new char[n];
        Arrays.fill(a, c);
        return new String(a);
    }

    @Test
    public void tokenGeneratorsUseSecureRandom() throws Exception {
        Field f = PasswordUtil.class.getDeclaredField("random");
        f.setAccessible(true);
        assertTrue(f.get(null) instanceof SecureRandom);
        Field c = CryptoUtil.class.getDeclaredField("RANDOM");
        c.setAccessible(true);
        assertTrue(c.get(null) instanceof SecureRandom);
    }

    @Test
    public void newHashesAreBcryptWithTheCurrentCostAndARandomSalt() {
        String a = PasswordUtil.getHashFromMd5(MD5);
        String b = PasswordUtil.getHashFromMd5(MD5);
        assertTrue(a, a.startsWith("$2a$" + PasswordUtil.BCRYPT_COST + "$"));
        assertEquals(60, a.length());
        assertNotEquals("a random salt each time", a, b);
        assertTrue(PasswordUtil.isBcrypt(a));
        assertFalse(PasswordUtil.needsRehash(a));
        assertTrue(PasswordUtil.passwordMatch(MD5, a));
        assertTrue(PasswordUtil.passwordMatch(MD5, b));
    }

    @Test
    public void aBcryptHashMatchesTheMd5InEitherCaseAndNothingElse() {
        String stored = PasswordUtil.getHashFromMd5(MD5.toLowerCase(Locale.ROOT));
        assertTrue(PasswordUtil.passwordMatch(MD5, stored));
        assertTrue(PasswordUtil.passwordMatch(MD5.toLowerCase(Locale.ROOT), stored));
        assertFalse("wrong password", PasswordUtil.passwordMatch(OTHER_MD5, stored));
        assertFalse(PasswordUtil.passwordMatch("password", stored));
        assertFalse(PasswordUtil.passwordMatch("", stored));
        assertFalse(PasswordUtil.passwordMatch(null, stored));
        assertFalse("the stored value itself is no password", PasswordUtil.passwordMatch(stored, stored));
    }

    @Test
    public void getHashFromRawProducesAV2HashMatchedByRawPasswordsOnly() {
        assertEquals(MD5, CryptoUtil.getMD5String("password"));
        String a = PasswordUtil.getHashFromRaw("password");
        String b = PasswordUtil.getHashFromRaw("password");
        assertTrue(a, a.startsWith(PasswordUtil.V2_PREFIX + "$2a$" + PasswordUtil.BCRYPT_COST + "$"));
        assertEquals(63, a.length());
        assertNotEquals("a random salt each time", a, b);
        assertTrue(PasswordUtil.isV2(a));
        assertFalse(PasswordUtil.isBcrypt(a));
        assertFalse(PasswordUtil.needsRehash(a, PasswordUtil.AUTH_VERSION_V2));
        assertTrue(PasswordUtil.passwordMatchRaw("password", a));
        assertTrue(PasswordUtil.passwordMatch("password", a, PasswordUtil.AUTH_VERSION_V2));
        assertFalse("wrong raw password", PasswordUtil.passwordMatchRaw("wrong", a));
        assertFalse("MD5 hex is not accepted as raw password", PasswordUtil.passwordMatchRaw(MD5, a));
        assertFalse("legacy v1 MD5 caller cannot sign into a v2 hash", PasswordUtil.passwordMatch(MD5, a));
        assertFalse("the stored value itself is no password", PasswordUtil.passwordMatchRaw(a, a));
        assertFalse(PasswordUtil.passwordMatchRaw("", a));
        assertFalse(PasswordUtil.passwordMatchRaw(null, a));
    }

    @Test
    public void v2HashesDoNotTruncateAt72BytesAndAcceptUnicodeAndSpecialChars() {
        String prefix = repeat('a', 72);
        String longA = prefix + "1";
        String longB = prefix + "2";
        String stored = PasswordUtil.getHashFromRaw(longA);
        assertTrue(PasswordUtil.passwordMatchRaw(longA, stored));
        assertFalse("character 73 must matter", PasswordUtil.passwordMatchRaw(longB, stored));

        String unicode = "p\u00e4ssw\u00f6rd-\u65e5\u672c\u8a9e-\0-!@#$%^&*()";
        String unicodeHash = PasswordUtil.getHashFromRaw(unicode);
        assertTrue(PasswordUtil.passwordMatchRaw(unicode, unicodeHash));
        assertFalse(PasswordUtil.passwordMatchRaw(unicode + "x", unicodeHash));
    }

    @Test
    public void v2RawPasswordValidationRejectsNullEmptyAndOverlong() {
        String overlong = repeat('x', PasswordUtil.MAX_RAW_PASSWORD_LENGTH + 1);
        for (String bad : new String[]{null, "", overlong}) {
            assertFalse(PasswordUtil.isValidRawPassword(bad));
            assertFalse(PasswordUtil.isValidNewPassword(bad, PasswordUtil.AUTH_VERSION_V2));
            try {
                PasswordUtil.getHashFromRaw(bad);
                fail("accepted: " + (bad == null ? "null" : "len=" + bad.length()));
            } catch (IllegalArgumentException expected) {
                // refused
            }
        }
        String atLimit = repeat('x', PasswordUtil.MAX_RAW_PASSWORD_LENGTH);
        assertTrue(PasswordUtil.isValidRawPassword(atLimit));
        assertTrue(PasswordUtil.isValidNewPassword(atLimit, PasswordUtil.AUTH_VERSION_V2));
        assertTrue(PasswordUtil.passwordMatchRaw(atLimit, PasswordUtil.hashForStorage(atLimit, PasswordUtil.AUTH_VERSION_V2)));
    }

    @Test
    public void verifyUpgradesLegacyAndV1HashesToV2AndNeverFallsBackOnV2() throws Exception {
        // v1 bcrypt -> upgraded to v2 on raw Auth v2 match
        String v1Bcrypt = PasswordUtil.getHashFromMd5(MD5);
        PasswordUtil.Verification fromV1 = PasswordUtil.verify("password", v1Bcrypt, PasswordUtil.AUTH_VERSION_V2);
        assertTrue(fromV1.isMatched());
        assertTrue(fromV1.needsUpgrade());
        assertTrue(PasswordUtil.isV2(fromV1.getUpgradedHash()));
        assertTrue(PasswordUtil.passwordMatchRaw("password", fromV1.getUpgradedHash()));

        // legacy SHA-1 -> upgraded to v2 on raw Auth v2 match
        String legacySha1 = legacy(MD5);
        PasswordUtil.Verification fromLegacy = PasswordUtil.verify("password", legacySha1, PasswordUtil.AUTH_VERSION_V2);
        assertTrue(fromLegacy.isMatched());
        assertTrue(fromLegacy.needsUpgrade());
        assertTrue(PasswordUtil.isV2(fromLegacy.getUpgradedHash()));
        assertTrue(PasswordUtil.passwordMatchRaw("password", fromLegacy.getUpgradedHash()));

        // wrong raw password -> never matches, never produces an upgrade hash
        PasswordUtil.Verification wrongOnV1 = PasswordUtil.verify("wrong", v1Bcrypt, PasswordUtil.AUTH_VERSION_V2);
        assertFalse(wrongOnV1.isMatched());
        assertFalse(wrongOnV1.needsUpgrade());
        PasswordUtil.Verification wrongOnLegacy = PasswordUtil.verify("wrong", legacySha1, PasswordUtil.AUTH_VERSION_V2);
        assertFalse(wrongOnLegacy.isMatched());
        assertFalse(wrongOnLegacy.needsUpgrade());

        // already-v2 at current cost -> matches directly, no upgrade
        String v2 = fromV1.getUpgradedHash();
        PasswordUtil.Verification directV2 = PasswordUtil.verify("password", v2, PasswordUtil.AUTH_VERSION_V2);
        assertTrue(directV2.isMatched());
        assertFalse(directV2.needsUpgrade());

        // v2 never falls back to MD5: sending MD5("password") under v2 or v1 fails
        assertFalse(PasswordUtil.verify(MD5, v2, PasswordUtil.AUTH_VERSION_V2).isMatched());
        assertFalse(PasswordUtil.verify(MD5, v2, PasswordUtil.AUTH_VERSION_V1).isMatched());
        assertFalse(PasswordUtil.verify(MD5, v2, null).isMatched());

        // low-cost v2 -> matches and upgrades to current cost
        String prehash = java.util.Base64.getEncoder().encodeToString(
                java.security.MessageDigest.getInstance("SHA-256")
                        .digest("password".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        String lowCostV2 = PasswordUtil.V2_PREFIX + BCrypt.withDefaults().hashToString(4, prehash.toCharArray());
        PasswordUtil.Verification raised = PasswordUtil.verify("password", lowCostV2, PasswordUtil.AUTH_VERSION_V2);
        assertTrue(raised.isMatched());
        assertTrue(raised.needsUpgrade());
        assertTrue(raised.getUpgradedHash().startsWith(PasswordUtil.V2_PREFIX + "$2a$" + PasswordUtil.BCRYPT_COST + "$"));
    }

    @Test
    public void unsupportedAuthVersionsAreRefusedCleanly() {
        String v2 = PasswordUtil.getHashFromRaw("password");
        String v1 = PasswordUtil.getHashFromMd5(MD5);
        for (Integer bad : new Integer[]{0, -1, 3, 99}) {
            assertFalse(PasswordUtil.isSupportedAuthVersion(bad));
            assertFalse(PasswordUtil.isValidNewPassword("password", bad));
            assertFalse(PasswordUtil.isValidNewPassword(MD5, bad));
            assertFalse(PasswordUtil.verify("password", v2, bad).isMatched());
            assertFalse(PasswordUtil.verify(MD5, v1, bad).isMatched());
            try {
                PasswordUtil.hashForStorage("password", bad);
                fail("accepted authVersion=" + bad);
            } catch (IllegalArgumentException expected) {
                // refused
            }
        }
        assertTrue(PasswordUtil.isSupportedAuthVersion(null));
        assertTrue(PasswordUtil.isSupportedAuthVersion(PasswordUtil.AUTH_VERSION_V1));
        assertTrue(PasswordUtil.isSupportedAuthVersion(PasswordUtil.AUTH_VERSION_V2));
    }

    @Test
    public void onlyAnMd5CanBeStored() {
        for (String bad : new String[]{null, "", "password", MD5 + "0", MD5.substring(1),
                "Z" + MD5.substring(1), MD5.substring(0, 31) + " "}) {
            try {
                PasswordUtil.getHashFromMd5(bad);
                fail("stored: " + bad);
            } catch (IllegalArgumentException expected) {
                // refused
            }
            assertFalse(bad, PasswordUtil.isMd5Hex(bad));
        }
        assertTrue(PasswordUtil.isMd5Hex(MD5));
        assertTrue(PasswordUtil.isMd5Hex(MD5.toLowerCase(Locale.ROOT)));
    }

    @Test
    public void aLegacyHashStillMatchesExactlyWhatWasSent() {
        String stored = legacy(MD5);
        assertEquals(40, stored.length());
        assertFalse(PasswordUtil.isBcrypt(stored));
        assertTrue(PasswordUtil.passwordMatch(MD5, stored));
        assertTrue("stored in lower case (install/lib/db.sh's sha1sum)",
                PasswordUtil.passwordMatch(MD5, stored.toLowerCase(Locale.ROOT)));
        assertFalse("the input is compared as sent, as 0.4.x did",
                PasswordUtil.passwordMatch(MD5.toLowerCase(Locale.ROOT), stored));
        assertFalse("wrong password", PasswordUtil.passwordMatch(OTHER_MD5, stored));
        assertFalse(PasswordUtil.passwordMatch(null, stored));
        assertFalse(PasswordUtil.passwordMatch(stored, stored));
        // 0.4.x's API took any string as a password: such an account still signs in
        assertTrue(PasswordUtil.passwordMatch("plain text", legacy("plain text")));
    }

    @Test
    public void legacyAndLowCostHashesNeedARehash() {
        assertTrue(PasswordUtil.needsRehash(legacy(MD5)));
        String lowCost = BCrypt.withDefaults().hashToString(4, MD5.toCharArray());
        assertTrue(PasswordUtil.passwordMatch(MD5, lowCost));
        assertTrue(PasswordUtil.needsRehash(lowCost));
        assertTrue(PasswordUtil.needsRehash(null));
        assertTrue(PasswordUtil.needsRehash("$2a$"));
        assertTrue(PasswordUtil.needsRehash("$2a$xx$"));
    }

    @Test
    public void otherBcryptVersionsAreAccepted() {
        for (BCrypt.Version v : new BCrypt.Version[]{BCrypt.Version.VERSION_2B, BCrypt.Version.VERSION_2Y}) {
            String stored = BCrypt.with(v).hashToString(4, MD5.toCharArray());
            assertTrue(stored, PasswordUtil.passwordMatch(MD5, stored));
            assertFalse(stored, PasswordUtil.passwordMatch(OTHER_MD5, stored));
        }
    }

    @Test
    public void malformedStoredValuesMatchNothingAndNeverThrow() {
        String good = PasswordUtil.getHashFromMd5(MD5);
        String[] malformed = {null, "", " ", MD5, "$", "$2", "$2a$12$", "$2a$12$short", good.substring(0, 59),
                good + "x", "$2a$xx$" + good.substring(7), "$2z$12$" + good.substring(7),
                legacy(MD5).substring(1), legacy(MD5) + "0", repeat('*', 40), "$1$abcdefgh$abcdefghijklmnopqrstuv"};
        String huge = repeat('x', 5000);
        for (String stored : malformed) {
            assertFalse("matched " + stored, PasswordUtil.passwordMatch(MD5, stored));
            assertFalse("matched " + stored, PasswordUtil.passwordMatch(null, stored));
            assertFalse("matched " + stored, PasswordUtil.passwordMatch(huge, stored));
        }
        assertFalse("an over-long input is refused", PasswordUtil.passwordMatch(huge, legacy(huge)));
    }

    /**
     * Every check runs one bcrypt, whatever is stored and entered: a legacy, malformed or missing hash (an unknown
     * account) and a non-MD5 input take as long as a real bcrypt check, so the time tells nothing about the account.
     * Without that bcrypt, those checks would take microseconds against a bcrypt's tens of milliseconds, so the
     * bound (a fifth of a bcrypt check) is far from both and does not depend on the machine's speed.
     */
    @Test
    public void everyCheckCostsOneBcrypt() throws Exception {
        String bcrypt = PasswordUtil.getHashFromMd5(MD5);
        String legacy = legacy(MD5);
        String v2 = PasswordUtil.getHashFromRaw("password");
        // The fastest of the runs: a loaded machine only slows the others down, so the bound can't fail from load.
        long bcryptCheck = minNanos(() -> PasswordUtil.passwordMatch(OTHER_MD5, bcrypt));
        long[] others = {
                medianNanos(() -> PasswordUtil.passwordMatch(OTHER_MD5, legacy)),
                medianNanos(() -> PasswordUtil.passwordMatch(MD5, legacy)),
                medianNanos(() -> PasswordUtil.passwordMatch(OTHER_MD5, null)),
                medianNanos(() -> PasswordUtil.passwordMatch(OTHER_MD5, "$2a$12$short")),
                medianNanos(() -> PasswordUtil.passwordMatch("not an md5", bcrypt)),
                medianNanos(() -> PasswordUtil.passwordMatch(MD5, v2)),
                medianNanos(() -> PasswordUtil.passwordMatchRaw("wrong", v2)),
                medianNanos(() -> PasswordUtil.passwordMatchRaw("wrong", PasswordUtil.V2_PREFIX + "short")),
                medianNanos(() -> PasswordUtil.passwordMatch("password", v2, 99)),
        };
        for (long t : others) {
            assertTrue("bcrypt check " + bcryptCheck + "ns, this one " + t + "ns", t * 5 > bcryptCheck);
        }
        Field dummy = PasswordUtil.class.getDeclaredField("dummyHash");
        dummy.setAccessible(true);
        String d = (String) dummy.get(null);
        assertNotNull(d);
        assertTrue("the stand-in costs what a stored hash does", d.startsWith("$2a$" + PasswordUtil.BCRYPT_COST + "$"));
    }

    /**
     * Comparisons do not stop at the first differing character: a stored hash differing from the right one only in
     * its last character is refused like any other (bcrypt compares with Bytes.equalsConstantTime, the legacy format
     * with MessageDigest.isEqual).
     */
    @Test
    public void aHashOffByItsLastCharacterIsRefused() {
        String legacy = legacy(MD5);
        char l = legacy.charAt(39);
        assertFalse(PasswordUtil.passwordMatch(MD5, legacy.substring(0, 39) + (l == 'A' ? 'B' : 'A')));
        String bcrypt = BCrypt.withDefaults().hashToString(4, MD5.toCharArray());
        char b = bcrypt.charAt(58);
        assertFalse(PasswordUtil.passwordMatch(MD5, bcrypt.substring(0, 58) + (b == 'O' ? 'P' : 'O') + bcrypt.charAt(59)));
    }

    private static long minNanos(Runnable r) {
        long min = Long.MAX_VALUE;
        r.run();
        for (int i = 0; i < 5; i++) {
            long s = System.nanoTime();
            r.run();
            min = Math.min(min, System.nanoTime() - s);
        }
        return min;
    }

    private static long medianNanos(Runnable r) {
        long[] t = new long[5];
        r.run();
        for (int i = 0; i < t.length; i++) {
            long s = System.nanoTime();
            r.run();
            t[i] = System.nanoTime() - s;
        }
        Arrays.sort(t);
        return t[t.length / 2];
    }
}
