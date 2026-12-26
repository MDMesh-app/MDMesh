// Derived from Headwind MDM (Apache-2.0); modified by the MDMesh contributors.
package com.hmdm.util;

import at.favre.lib.crypto.bcrypt.BCrypt;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.Random;

public class PasswordUtil {
    public static final int PASS_STRENGTH_NONE = 0;
    public static final int PASS_STRENGTH_ALPHADIGIT = 1;
    public static final int PASS_STRENGTH_SPECIAL = 2;

    /** Wire auth version for legacy clients sending MD5(password) in 32-character hex. */
    public static final int AUTH_VERSION_V1 = 1;
    /** Wire auth version for clients sending raw TLS-protected passwords (ADR-0010). */
    public static final int AUTH_VERSION_V2 = 2;

    /**
     * Prefix identifying a v2 stored hash: {@code "v2:" + bcrypt(Base64(SHA-256(UTF-8(raw))))}, 63 characters
     * (fits {@code users.password varchar(100)} with no schema migration).
     */
    public static final String V2_PREFIX = "v2:";

    /** Maximum accepted length for a raw password on the wire, in characters. */
    public static final int MAX_RAW_PASSWORD_LENGTH = 1024;

    // SecureRandom: this generator feeds passwords, authTokens (session/JWT binding) and password-reset tokens.
    private static final Random random = new SecureRandom();

    private static final String PASS_CHARS = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ_-.,!#$%()=+;*/";
    private static int DIGIT_START = 0;
    private static int DIGIT_END = 9;
    private static int ALPHA_LOWER_START = 10;
    private static int ALPHA_LOWER_END = 35;
    private static int ALPHA_CAPS_START = 36;
    private static int ALPHA_CAPS_END = 61;
    private static int ALPHA_CHAR_START = 62;
    private static int ALPHA_CHAR_END = 76;

    /*
     * Stored password formats (users.password, varchar(100)):
     *
     *   v2       "v2:$2a$" + cost + salt and hash, 63 characters: bcrypt(Base64(SHA-256(UTF-8(raw)))), random salt,
     *            cost BCRYPT_COST. Written for every Auth v2 password create/reset/change and transparent upgrade on
     *            first Auth v2 sign-in. Pre-hashing with SHA-256 avoids bcrypt's 72-byte truncation and NUL quirks.
     *   v1       "$2a$" + cost + salt and hash, 60 characters: bcrypt(UPPER(md5)), random salt, cost BCRYPT_COST.
     *            Written by 0.5.x–0.7.0 and by legacy Auth v1 clients. Accepted for Auth v2 sign-in via server-side
     *            MD5(raw) once, then transparently upgraded to v2 on success.
     *   legacy   SHA-1(md5 + PASS_SALT) in hex, 40 characters, one salt for every account: what releases up to 0.4.x
     *            wrote (and the installers' seed still writes, install/lib/db.sh). Still accepted; upgraded to v2 on
     *            Auth v2 sign-in or to v1 bcrypt on Auth v1 sign-in.
     *
     * Prefixes separate all formats unambiguously: "v2:" (v2), "$2" (v1 bcrypt), 40 hex chars (legacy SHA-1).
     */

    private static final String PASS_SALT = "5YdSYHyg2U";

    /** bcrypt work factor of every hash written now. A stored hash with a lower cost is replaced at sign-in. */
    public static final int BCRYPT_COST = 11;

    /** The modular crypt prefix of bcrypt ($2a$, $2b$, $2y$). */
    private static final String BCRYPT_PREFIX = "$2";

    private static final int LEGACY_LENGTH = 40;

    /** The longest input compared with a legacy hash, in characters. */
    private static final int MAX_LEGACY_INPUT = 1024;

    /** What a non-MD5 or invalid input is checked as, so a malformed input costs one bcrypt like a real check. */
    private static final String FILLER_MD5 = "00000000000000000000000000000000";

    /** A bcrypt hash of a random value, compared with when there is no bcrypt hash to check (built on first use). */
    private static volatile String dummyHash;

    /** Result of verifying a wire credential against a stored hash, including any transparent upgrade hash. */
    public static final class Verification {
        private static final Verification FAILED = new Verification(false, null);
        private static final Verification MATCHED = new Verification(true, null);

        private final boolean matched;
        private final String upgradedHash;

        private Verification(boolean matched, String upgradedHash) {
            this.matched = matched;
            this.upgradedHash = upgradedHash;
        }

        public static Verification failed() {
            return FAILED;
        }

        public static Verification matched() {
            return MATCHED;
        }

        public static Verification matchedWithUpgrade(String upgradedHash) {
            return new Verification(true, upgradedHash);
        }

        public boolean isMatched() {
            return matched;
        }

        public boolean needsUpgrade() {
            return matched && upgradedHash != null;
        }

        public String getUpgradedHash() {
            return upgradedHash;
        }
    }

    /** Whether {@code authVersion} is supported on the wire: null/1 (legacy MD5) or 2 (raw TLS-protected password). */
    public static boolean isSupportedAuthVersion(Integer authVersion) {
        return authVersion == null || authVersion == AUTH_VERSION_V1 || authVersion == AUTH_VERSION_V2;
    }

    /** Whether {@code authVersion} selects Auth v2 (raw password). */
    public static boolean isAuthV2(Integer authVersion) {
        return Integer.valueOf(AUTH_VERSION_V2).equals(authVersion);
    }

    /** Whether {@code password} is acceptable as a raw Auth v2 password (non-empty and bounded in length). */
    public static boolean isValidRawPassword(String password) {
        return password != null && !password.isEmpty() && password.length() <= MAX_RAW_PASSWORD_LENGTH;
    }

    /**
     * Whether {@code password} is a valid new password for a wire request declaring {@code authVersion}:
     * non-empty raw password (up to {@value #MAX_RAW_PASSWORD_LENGTH} chars) for v2, 32-char MD5 hex for v1.
     */
    public static boolean isValidNewPassword(String password, Integer authVersion) {
        if (!isSupportedAuthVersion(authVersion)) {
            return false;
        }
        return isAuthV2(authVersion) ? isValidRawPassword(password) : isMd5Hex(password);
    }

    /**
     * Hashes a new password received on the wire for storage: {@code v2:$2a$11$...} for Auth v2, or v1 bcrypt of the
     * upper-cased MD5 for Auth v1.
     *
     * @throws IllegalArgumentException if {@code authVersion} is unsupported or {@code password} fails validation.
     */
    public static String hashForStorage(String password, Integer authVersion) {
        if (!isSupportedAuthVersion(authVersion)) {
            throw new IllegalArgumentException("Unsupported authVersion: " + authVersion);
        }
        return isAuthV2(authVersion) ? getHashFromRaw(password) : getHashFromMd5(password);
    }

    /**
     * The v2 stored hash for a raw password: {@code "v2:" + bcrypt(Base64(SHA-256(UTF-8(password))))}, cost
     * {@link #BCRYPT_COST}, random salt (63 characters).
     *
     * @throws IllegalArgumentException if {@code password} is null, empty, or longer than
     *                                  {@value #MAX_RAW_PASSWORD_LENGTH} characters.
     */
    public static String getHashFromRaw(String password) {
        if (!isValidRawPassword(password)) {
            throw new IllegalArgumentException(
                    "A raw password must be non-empty and at most " + MAX_RAW_PASSWORD_LENGTH + " characters");
        }
        return V2_PREFIX + BCrypt.withDefaults().hashToString(BCRYPT_COST, v2BcryptInput(password));
    }

    /**
     * Whether {@code value} is what legacy Auth v1 clients send for a password: an MD5 in hex, 32 characters, either
     * case.
     */
    public static boolean isMd5Hex(String value) {
        if (value == null || value.length() != 32) {
            return false;
        }
        for (int i = 0; i < 32; i++) {
            char c = value.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
                return false;
            }
        }
        return true;
    }

    /**
     * The v1 value stored for the MD5 (hex) a legacy client sends: bcrypt of it upper-cased, cost {@link #BCRYPT_COST},
     * random salt, "$2a$11$..." (60 characters).
     *
     * @throws IllegalArgumentException if {@code md5} is not 32 hex characters ({@link #isMd5Hex}). Callers taking
     *                                  a new password from a request check that first and answer a validation error.
     */
    public static String getHashFromMd5(String md5) {
        if (!isMd5Hex(md5)) {
            throw new IllegalArgumentException("A password is stored from its MD5 in hex (32 characters)");
        }
        return BCrypt.withDefaults().hashToString(BCRYPT_COST, upper(md5));
    }

    /**
     * Verifies a legacy Auth v1 credential (MD5 hex) against {@code dbPass}. Never throws and always costs one bcrypt
     * verification. Never matches a {@code v2:} stored hash.
     */
    public static boolean passwordMatch(String enteredPass, String dbPass) {
        return passwordMatch(enteredPass, dbPass, AUTH_VERSION_V1);
    }

    /**
     * Verifies a raw password against {@code dbPass} in any stored format ({@code v2:}, v1 bcrypt, or legacy SHA-1)
     * without computing an upgrade hash. Never throws and always costs one bcrypt verification.
     */
    public static boolean passwordMatchRaw(String rawPassword, String dbPass) {
        return passwordMatch(rawPassword, dbPass, AUTH_VERSION_V2);
    }

    /**
     * Verifies {@code enteredPass} under wire {@code authVersion} (null/1: MD5 hex; 2: raw password) against
     * {@code dbPass}, without computing an upgrade hash. Never throws. Every call costs one bcrypt verification,
     * whatever is stored (v2, v1 bcrypt, legacy SHA-1, malformed or null) and whatever was entered, so the time taken
     * tells nothing about the account, its hash version, or how far a guess matched.
     */
    public static boolean passwordMatch(String enteredPass, String dbPass, Integer authVersion) {
        if (!isSupportedAuthVersion(authVersion)) {
            burnOneCheck(FILLER_MD5.toCharArray());
            return false;
        }
        return isAuthV2(authVersion)
                ? passwordMatchV2(enteredPass, dbPass)
                : passwordMatchV1(enteredPass, dbPass);
    }

    /**
     * Canonical verification + transparent upgrade computation for all sign-in and current-password checks.
     * <ul>
     *     <li>Under Auth v2: verifies {@code v2:} hashes directly (never falling back to MD5); verifies v1 bcrypt and
     *     legacy SHA-1 hashes via server-side {@code MD5(raw)} once and returns a fresh {@code v2:} upgrade hash on
     *     success. Also raises a low-cost {@code v2:} hash to {@link #BCRYPT_COST}.</li>
     *     <li>Under Auth v1: keeps legacy MD5 verification for v1 bcrypt and legacy SHA-1 hashes (upgrading legacy
     *     SHA-1 / low-cost v1 bcrypt to current-cost v1 bcrypt), and refuses {@code v2:} hashes in constant time.</li>
     * </ul>
     */
    public static Verification verify(String enteredPass, String dbPass, Integer authVersion) {
        if (!passwordMatch(enteredPass, dbPass, authVersion)) {
            return Verification.failed();
        }
        if (isAuthV2(authVersion)) {
            if (needsRehash(dbPass, AUTH_VERSION_V2)) {
                return Verification.matchedWithUpgrade(getHashFromRaw(enteredPass));
            }
            return Verification.matched();
        }
        if (needsRehash(dbPass, AUTH_VERSION_V1) && isMd5Hex(enteredPass)) {
            return Verification.matchedWithUpgrade(getHashFromMd5(enteredPass));
        }
        return Verification.matched();
    }

    /**
     * Whether a stored hash that just matched should be replaced under Auth v1: a legacy hash, or a bcrypt hash below
     * {@link #BCRYPT_COST}. For a {@code v2:} hash, returns whether its bcrypt cost is below {@link #BCRYPT_COST}.
     */
    public static boolean needsRehash(String dbPass) {
        if (isV2(dbPass)) {
            return bcryptCostBelowCurrent(dbPass.substring(V2_PREFIX.length()));
        }
        if (!isBcrypt(dbPass)) {
            return true;
        }
        return bcryptCostBelowCurrent(dbPass);
    }

    /**
     * Whether a stored hash that just matched under {@code authVersion} should be upgraded: under Auth v2, any
     * non-{@code v2:} hash or a {@code v2:} hash below {@link #BCRYPT_COST}; under Auth v1, {@link #needsRehash(String)}.
     */
    public static boolean needsRehash(String dbPass, Integer authVersion) {
        if (isAuthV2(authVersion)) {
            return !isV2(dbPass) || bcryptCostBelowCurrent(dbPass.substring(V2_PREFIX.length()));
        }
        return needsRehash(dbPass);
    }

    /** Whether {@code dbPass} is in the v2 format (by its {@code v2:} prefix; it may still be malformed). */
    public static boolean isV2(String dbPass) {
        return dbPass != null && dbPass.startsWith(V2_PREFIX);
    }

    /** Whether {@code dbPass} is in the bare v1 bcrypt format (by its {@code $2} prefix; it may still be malformed). */
    public static boolean isBcrypt(String dbPass) {
        return dbPass != null && dbPass.startsWith(BCRYPT_PREFIX);
    }

    private static boolean passwordMatchV2(String raw, String dbPass) {
        boolean validRaw = isValidRawPassword(raw);
        if (isV2(dbPass)) {
            char[] candidate = validRaw ? v2BcryptInput(raw) : FILLER_MD5.toCharArray();
            return verifyBcrypt(candidate, dbPass.substring(V2_PREFIX.length())) && validRaw;
        }
        if (isBcrypt(dbPass)) {
            char[] candidate = validRaw ? upper(CryptoUtil.getMD5String(raw)) : FILLER_MD5.toCharArray();
            return verifyBcrypt(candidate, dbPass) && validRaw;
        }
        burnOneCheck(FILLER_MD5.toCharArray());
        if (!validRaw) {
            return false;
        }
        return legacyMatch(CryptoUtil.getMD5String(raw), dbPass);
    }

    private static boolean passwordMatchV1(String enteredPass, String dbPass) {
        boolean md5 = isMd5Hex(enteredPass);
        char[] candidate = md5 ? upper(enteredPass) : FILLER_MD5.toCharArray();
        if (isV2(dbPass)) {
            // A v1 client sends only MD5(password); it cannot match a v2 hash of the raw password.
            burnOneCheck(candidate);
            return false;
        }
        if (isBcrypt(dbPass)) {
            return verifyBcrypt(candidate, dbPass) && md5;
        }
        burnOneCheck(candidate);
        return legacyMatch(enteredPass, dbPass);
    }

    private static boolean verifyBcrypt(char[] candidate, String bcryptHash) {
        if (!isBcrypt(bcryptHash)) {
            burnOneCheck(candidate);
            return false;
        }
        BCrypt.Result result;
        try {
            result = BCrypt.verifyer().verify(candidate, bcryptHash);
        } catch (RuntimeException e) {
            result = null;
        }
        if (result == null || !result.validFormat) {
            burnOneCheck(candidate);    // malformed: no bcrypt ran, so run one
            return false;
        }
        return result.verified;
    }

    private static boolean bcryptCostBelowCurrent(String bcryptHash) {
        if (!isBcrypt(bcryptHash)) {
            return true;
        }
        try {
            return Integer.parseInt(bcryptHash.substring(4, 6)) < BCRYPT_COST;
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static char[] v2BcryptInput(String raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(digest).toCharArray();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static boolean legacyMatch(String enteredPass, String dbPass) {
        if (enteredPass == null || enteredPass.length() > MAX_LEGACY_INPUT
                || dbPass == null || dbPass.length() != LEGACY_LENGTH) {
            return false;
        }
        byte[] expected = dbPass.toUpperCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
        byte[] actual = CryptoUtil.getSHA1String(enteredPass + PASS_SALT).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, actual);
    }

    private static char[] upper(String md5) {
        return md5.toUpperCase(Locale.ROOT).toCharArray();
    }

    /** One bcrypt verification whose result is ignored: a check with no well-formed bcrypt hash to compare. */
    private static void burnOneCheck(char[] candidate) {
        String h = dummyHash;
        if (h == null) {
            h = BCrypt.withDefaults().hashToString(BCRYPT_COST, generateToken().toCharArray());
            dummyHash = h;
        }
        BCrypt.verifyer().verify(candidate, h);
    }

    public static boolean checkPassword(String password, int length, int strength) {
        if (password.length() < length) {
            return false;
        }

        if (strength == PASS_STRENGTH_NONE) {
            return true;
        }

        boolean hasDigits = false;
        boolean hasLower = false;
        boolean hasCaps = false;
        boolean hasSpecial = false;

        for (int n = 0; n < password.length(); n++) {
            int i = PASS_CHARS.indexOf(password.charAt(n));
            if (i == -1) {
                hasSpecial = true;
            } else if (i >= DIGIT_START && i <= DIGIT_END) {
                hasDigits = true;
            } else if (i >= ALPHA_LOWER_START && i <= ALPHA_LOWER_END) {
                hasLower = true;
            } else if (i >= ALPHA_CAPS_START && i <= ALPHA_CAPS_END) {
                hasCaps = true;
            } else if (i >= ALPHA_CHAR_START && i <= ALPHA_CHAR_END) {
                hasSpecial = true;
            }
        }
        if (strength == PASS_STRENGTH_ALPHADIGIT) {
            return hasDigits && hasLower && hasCaps;
        }
        if (strength == PASS_STRENGTH_SPECIAL) {
            return hasDigits && hasLower && hasCaps && hasSpecial;
        }
        // Reserved
        return false;
    }

    public static String generatePassword(int length, int strength) {
        int realLength = length < 8 ? 8 : length;

        int charIntervalEnd = DIGIT_END;
        switch (strength) {
            case PASS_STRENGTH_NONE:
                charIntervalEnd = DIGIT_END;
                break;
            case PASS_STRENGTH_ALPHADIGIT:
                charIntervalEnd = ALPHA_CAPS_END;
                break;
            case PASS_STRENGTH_SPECIAL:
                charIntervalEnd = ALPHA_CHAR_END;
                break;
        }

        StringBuilder b = new StringBuilder();
        for (int n = 0; n < realLength - 3; n++) {
            int index = random.nextInt(charIntervalEnd + 1);
            b.append(PASS_CHARS.charAt(index));
        }

        String password = b.toString();
        if (!checkPassword(password, length, strength)) {
            // Let's update password to match rules
            int index = random.nextInt(DIGIT_END - DIGIT_START + 1);
            b.append(PASS_CHARS.charAt(index));
            index = random.nextInt(ALPHA_LOWER_END - ALPHA_LOWER_START + 1);
            b.append(PASS_CHARS.charAt(ALPHA_LOWER_START + index));
            index = random.nextInt(ALPHA_CAPS_END - ALPHA_CAPS_START + 1);
            b.append(PASS_CHARS.charAt(ALPHA_CAPS_START + index));
            if (strength == PASS_STRENGTH_SPECIAL) {
                index = random.nextInt(ALPHA_CHAR_END - ALPHA_CHAR_START + 1);
                b.append(PASS_CHARS.charAt(ALPHA_CHAR_START + index));
            }
        } else {
            for (int n = 0; n < 3; n++) {
                int index = random.nextInt(charIntervalEnd + 1);
                b.append(PASS_CHARS.charAt(index));
            }
        }
        password = b.toString();
        return password;
    }

    public static String generateToken() {
        StringBuilder b = new StringBuilder();
        for (int n = 0; n < 20; n++) {
            b.append(PASS_CHARS.charAt(random.nextInt(ALPHA_CAPS_END)));
        }
        return b.toString();
    }

}
