package dev.dsh.jdxbremote;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;

/**
 * Persists the small amount of security state that must survive process death:
 * whether the user explicitly logged out, whether a secret/Keystore clear was not confirmed,
 * and which cookie clear still needs a confirmed retry. No plaintext secret is stored here.
 *
 * <p>A synchronous commit is intentional: these flags are written before destructive cleanup or
 * before auto-login is re-enabled, so a process kill cannot silently drop the safety gate.</p>
 */
@SuppressLint("ApplySharedPref")
final class SessionSafetyStore {
    private static final String PREFS = "jdxb_remote_session_safety";
    private static final String KEY_LOGGED_OUT = "logged_out";
    private static final String KEY_SECRET_CLEAR_PENDING = "secret_clear_pending";
    private static final String KEY_COOKIE_CLEAR_PURPOSE = "cookie_clear_purpose";

    private final SharedPreferences prefs;

    SessionSafetyStore(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    boolean isLoggedOut() {
        return prefs.getBoolean(KEY_LOGGED_OUT, false);
    }

    void setLoggedOut(boolean value) {
        prefs.edit().putBoolean(KEY_LOGGED_OUT, value).commit();
    }

    boolean isSecretClearPending() {
        return prefs.getBoolean(KEY_SECRET_CLEAR_PENDING, false);
    }

    void setSecretClearPending(boolean value) {
        prefs.edit().putBoolean(KEY_SECRET_CLEAR_PENDING, value).commit();
    }

    CookieClearTracker.Purpose pendingCookieClearPurpose() {
        String name = prefs.getString(KEY_COOKIE_CLEAR_PURPOSE, null);
        if (name == null || name.isEmpty()) return null;
        try {
            return CookieClearTracker.Purpose.valueOf(name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    void setPendingCookieClear(CookieClearTracker.Purpose purpose) {
        SharedPreferences.Editor editor = prefs.edit();
        if (purpose == null) editor.remove(KEY_COOKIE_CLEAR_PURPOSE);
        else editor.putString(KEY_COOKIE_CLEAR_PURPOSE, purpose.name());
        editor.commit();
    }
}
