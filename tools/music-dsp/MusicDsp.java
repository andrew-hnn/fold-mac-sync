import android.os.*;
import java.lang.reflect.*;
import java.nio.*;
import java.util.*;

/**
 * Asks the phone's low-power audio chip to report music (Qualcomm ACD, context AMBIENCE_MUSIC).
 * Runs as shell: CLASSPATH=/data/local/tmp/musicdsp.jar app_process /system/bin MusicDsp [seconds] [threshold] [step]
 * Records nothing: capture is not requested, only detection events are printed.
 */
public class MusicDsp {
    static final UUID ACD = UUID.fromString("4e93281b-296e-4d73-9833-2710c3c7c1db");
    static final int MUSIC = 0x08001336;
    static final long T0 = SystemClock.elapsedRealtime();

    static void log(String s) {
        System.out.printf(Locale.ROOT, "%tT +%.1fs %s%n", new Date(), (SystemClock.elapsedRealtime() - T0) / 1000f, s);
    }

    public static void main(String[] a) throws Exception {
        long secs = a.length > 0 ? Long.parseLong(a[0]) : 60;
        int threshold = a.length > 1 ? Integer.parseInt(a[1]) : 50;
        int step = a.length > 2 ? Integer.parseInt(a[2]) : 10;
        Looper.prepareMainLooper();

        Class<?> st = Class.forName("android.hardware.soundtrigger.SoundTrigger");
        Class<?> idC = Class.forName("android.media.permission.Identity");
        Class<?> lsC = Class.forName("android.hardware.soundtrigger.SoundTrigger$StatusListener");
        Class<?> smC = Class.forName("android.hardware.soundtrigger.SoundTrigger$SoundModel");
        Class<?> gmC = Class.forName("android.hardware.soundtrigger.SoundTrigger$GenericSoundModel");
        Class<?> rcC = Class.forName("android.hardware.soundtrigger.SoundTrigger$RecognitionConfig");

        Object id = idC.getConstructor().newInstance();
        idC.getField("uid").setInt(id, android.os.Process.myUid());
        idC.getField("pid").setInt(id, android.os.Process.myPid());
        idC.getField("packageName").set(id, "com.android.shell");
        idC.getField("attributionTag").set(id, null);

        ArrayList<Object> mods = new ArrayList<>();
        Object rc = st.getMethod("listModulesAsOriginator", ArrayList.class, idC).invoke(null, mods, id);
        log("listModules=" + rc + " " + mods);
        Object pick = null;
        for (Object m : mods) {
            String impl = (String) m.getClass().getMethod("getImplementor").invoke(m);
            if (impl != null && impl.toLowerCase(Locale.ROOT).contains("qualcomm")) { pick = m; break; }
        }
        if (pick == null) { log("no Qualcomm module"); return; }
        int moduleId = (Integer) pick.getClass().getMethod("getId").invoke(pick);

        final Object[] module = new Object[1];
        final int[] handle = {0};
        final Object[] config = new Object[1];
        final boolean[] done = {false};
        Handler h = new Handler(Looper.getMainLooper());

        InvocationHandler ih = (p, m, args) -> {
            switch (m.getName()) {
                case "onRecognition": onEvent(args[0]); restart(module[0], handle[0], config[0], h, done); return null;
                case "hashCode": return System.identityHashCode(p);
                case "equals": return p == args[0];
                case "toString": return "listener";
                default: log(m.getName() + " " + Arrays.toString(args));
            }
            return null;
        };
        Object listener = Proxy.newProxyInstance(lsC.getClassLoader(), new Class<?>[]{lsC}, ih);
        module[0] = st.getMethod("attachModuleAsOriginator", int.class, lsC, Handler.class, idC)
                .invoke(null, moduleId, listener, h, id);
        if (module[0] == null) { log("attach failed, see logcat"); return; }
        Class<?> mc = module[0].getClass();
        log("attached module " + moduleId);
        try {
            // No model bytes: the audio HAL loads /vendor/etc/models/acd/music.eai by itself.
            Object model = gmC.getConstructor(UUID.class, UUID.class, byte[].class)
                    .newInstance(UUID.randomUUID(), ACD, new byte[0]);
            Object r = mc.getMethod("loadSoundModel", smC, int[].class).invoke(module[0], model, handle);
            log("loadSoundModel=" + r + " handle=" + handle[0]);
            if ((Integer) r != 0) return;

            // st_param_header{key 5, size}, acd_recognition_cfg{version, count}, acd_per_context_cfg{id, threshold, step}
            ByteBuffer b = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(5).putInt(20).putInt(1).putInt(1).putInt(MUSIC).putInt(threshold).putInt(step);
            config[0] = recognitionConfig(rcC, b.array());
            r = mc.getMethod("startRecognition", int.class, rcC).invoke(module[0], handle[0], config[0]);
            log("startRecognition=" + r + " threshold=" + threshold + " step=" + step);
            if ((Integer) r != 0) return;
            h.postDelayed(() -> { done[0] = true; Looper.getMainLooper().quit(); }, secs * 1000);
            try { Looper.loop(); } catch (IllegalStateException e) { log("loop ended: " + e.getMessage()); }
        } finally {
            if (handle[0] != 0) {
                log("stop=" + mc.getMethod("stopRecognition", int.class).invoke(module[0], handle[0]));
                log("unload=" + mc.getMethod("unloadSoundModel", int.class).invoke(module[0], handle[0]));
            }
            mc.getMethod("detach").invoke(module[0]);
            log("detached");
            System.exit(0);
        }
    }

    static Object recognitionConfig(Class<?> rcC, byte[] data) throws Exception {
        try {
            Class<?> kx = Class.forName("[Landroid.hardware.soundtrigger.SoundTrigger$KeyphraseRecognitionExtra;");
            return rcC.getConstructor(boolean.class, boolean.class, kx, byte[].class).newInstance(false, true, null, data);
        } catch (NoSuchMethodException e) {
            Class<?> bC = Class.forName("android.hardware.soundtrigger.SoundTrigger$RecognitionConfig$Builder");
            Object b = bC.getConstructor().newInstance();
            for (Method m : bC.getMethods()) {
                if (m.getName().equals("setData")) m.invoke(b, (Object) data);
                if (m.getName().toLowerCase(Locale.ROOT).contains("multipletriggers")) m.invoke(b, true);
            }
            return bC.getMethod("build").invoke(b);
        }
    }

    static void onEvent(Object e) throws Exception {
        Class<?> c = Class.forName("android.hardware.soundtrigger.SoundTrigger$RecognitionEvent");
        int status = c.getField("status").getInt(e);
        byte[] d = (byte[]) c.getField("data").get(e);
        StringBuilder s = new StringBuilder("EVENT status=" + status + " bytes=" + (d == null ? 0 : d.length));
        // st_param_header{key, size}, acd_context_event{version, u64 time, count}, then {id, type, confidence, u64 time}
        if (d != null && d.length >= 24) {
            ByteBuffer b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN);
            int count = b.getInt(20);
            for (int i = 0, o = 24; i < count && o + 20 <= d.length; i++, o += 20) {
                int type = b.getInt(o + 4);
                s.append(String.format(Locale.ROOT, " context=0x%08x %s confidence=%d", b.getInt(o),
                        type == 0 ? "STOPPED" : type == 1 ? "STARTED" : type == 2 ? "DETECTED" : "type" + type, b.getInt(o + 8)));
            }
        }
        if (d != null) {
            s.append(" raw=");
            for (byte x : d) s.append(String.format("%02x", x));
        }
        log(s.toString());
    }

    /** One report ends a recognition, unless the chip keeps it going. Status 3 means it is still running. */
    static void restart(Object module, int handle, Object config, Handler h, boolean[] done) {
        h.postDelayed(() -> {
            if (done[0]) return;
            try {
                Object r = module.getClass().getMethod("startRecognition", int.class, config.getClass())
                        .invoke(module, handle, config);
                log("restart=" + r);
            } catch (Exception x) { log("restart failed: " + x); }
        }, 500);
    }
}
