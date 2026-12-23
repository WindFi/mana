package android.os;

/**
 * Minimal pure-JVM stub for {@code android.os.Bundle} so unit tests can construct
 * {@code androidx.appfunctions:1.0.0} exceptions (which pass {@code Bundle.EMPTY} as a
 * non-null Kotlin parameter) without adding Robolectric.
 *
 * Lives strictly under {@code src/test} and is never packaged into the APK.
 */
public final class Bundle {
    public static final Bundle EMPTY = new Bundle();

    public Bundle() {
    }
}
