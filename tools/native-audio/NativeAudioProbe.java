import com.Lilith.FMusic.fancy.audio.JniAudio;
import java.nio.ByteBuffer;

/** CI smoke check: runners need no sound card or ASIO driver. Never opens a stream. */
public final class NativeAudioProbe {
    public static void main(String[] args) {
        System.load(args[0]);
        if (JniAudio.version() != 1) throw new AssertionError("Native audio ABI mismatch");
        int mode = Integer.parseInt(args[1]);
        try {
            String devices = JniAudio.devices(mode);
            if (devices == null) throw new AssertionError("Native device enumeration returned null");
            System.out.println("Device enumeration: PASS (an empty list is valid)");
        } catch (IllegalStateException unavailable) {
            // Hosted runners may have neither an audio service nor audio hardware.
            // Linkage errors and malformed JNI returns still fail the check.
            System.out.println("Device enumeration: UNAVAILABLE: " + unavailable.getMessage());
        }
        // Resolve every JNI export. A zero sample rate fails before any device is opened.
        expectFailure("open", () -> JniAudio.open(mode, "", 0, 2, 200));
        expectFailure("write", () -> JniAudio.write(0, ByteBuffer.allocateDirect(4), 4));
        expectFailure("control", () -> JniAudio.control(0, 1, 0f));
        expectFailure("stats", () -> JniAudio.stats(0, new long[9]));
        JniAudio.close(0);
        System.out.println("Native audio ABI 1, all seven JNI exports and exception handling: PASS");
    }

    private static void expectFailure(String method, Runnable call) {
        try {
            call.run();
            throw new AssertionError(method + " accepted invalid input");
        } catch (IllegalStateException expected) {
            // A missing JNI export throws UnsatisfiedLinkError and must fail the probe.
        }
    }
}
