import com.Lilith.FMusic.dango.audio.JniAudio;

/** CI smoke check: runners need no sound card or ASIO driver. Never opens a stream. */
public final class NativeAudioProbe {
    public static void main(String[] args) {
        System.load(args[0]);
        if (JniAudio.version() != 1) throw new AssertionError("Native audio ABI mismatch");
        try {
            String devices = JniAudio.devices(Integer.parseInt(args[1]));
            if (devices == null) throw new AssertionError("Native device enumeration returned null");
            System.out.println("Device enumeration: PASS (an empty list is valid)");
        } catch (IllegalStateException unavailable) {
            // Hosted runners may have neither an audio service nor audio hardware.
            // Linkage errors and malformed JNI returns still fail the check.
            System.out.println("Device enumeration: UNAVAILABLE: " + unavailable.getMessage());
        }
        try {
            JniAudio.stats(0, new long[9]);
            throw new AssertionError("Invalid native handle was accepted");
        } catch (IllegalStateException expected) {
            System.out.println("Native audio ABI 1 and JNI exception handling: PASS");
        }
    }
}
