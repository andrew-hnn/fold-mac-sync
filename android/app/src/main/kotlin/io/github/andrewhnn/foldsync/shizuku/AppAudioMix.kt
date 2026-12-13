package io.github.andrewhnn.foldsync.shizuku

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.os.HandlerThread
import android.util.Log

/**
 * One app's playback as an AudioPolicy loopback mix (shell holds MODIFY_AUDIO_ROUTING): a RULE_MATCH_UID rule with
 * ROUTE_FLAG_LOOP_BACK only, so that app's audio goes to the mix instead of the speaker and is read back through
 * the policy's record sink before any volume is applied. Other apps keep playing on the Fold. The policy is
 * unregistered when the source is released (and by the system if this process dies).
 *
 * AudioPolicy, AudioMix and AudioMixingRule are system APIs, reached by reflection.
 */
internal object AppAudioMix {
    private const val TAG = "FoldSyncAirPlay"
    private const val RULE_MATCH_UID = 0x4
    private const val ROUTE_FLAG_LOOP_BACK = 0x2

    private val looperThread by lazy { HandlerThread("foldsync-app-mix").apply { start() } }

    fun open(sampleRate: Int, uid: Int): OutputAudioShell.Source {
        val ctx = checkNotNull(CallAudioProbe.shellContext()) { "no shell context" }
        val audio = checkNotNull(CallAudioProbe.shellAudioManager(ctx)) { "no AudioManager" }
        val format = AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()

        val ruleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
        val ruleBuilder = ruleBuilderClass.getConstructor().newInstance()
        ruleBuilderClass.getMethod("addMixRule", Int::class.javaPrimitiveType, Any::class.java)
            .invoke(ruleBuilder, RULE_MATCH_UID, uid)
        val rule = ruleBuilderClass.getMethod("build").invoke(ruleBuilder)

        val ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
        val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
        val mixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
        val mixBuilder = mixBuilderClass.getConstructor(ruleClass).newInstance(rule)
        mixBuilderClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, format)
        mixBuilderClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(mixBuilder, ROUTE_FLAG_LOOP_BACK)
        val mix = mixBuilderClass.getMethod("build").invoke(mixBuilder)

        val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
        val policyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
        val policyBuilder = policyBuilderClass.getConstructor(Context::class.java).newInstance(ctx)
        policyBuilderClass.getMethod("addMix", mixClass).invoke(policyBuilder, mix)
        policyBuilderClass.getMethod("setLooper", android.os.Looper::class.java).invoke(policyBuilder, looperThread.looper)
        val policy = policyBuilderClass.getMethod("build").invoke(policyBuilder)

        val register = AudioManager::class.java.getMethod("registerAudioPolicy", policyClass)
        val unregister = AudioManager::class.java.getMethod("unregisterAudioPolicy", policyClass)
        val result = register.invoke(audio, policy) as Int
        check(result == 0) { "registerAudioPolicy=$result" }
        val release = { runCatching { unregister.invoke(audio, policy) }; Unit }
        val record = try {
            (policyClass.getMethod("createAudioRecordSink", mixClass).invoke(policy, mix) as AudioRecord).also {
                it.startRecording()
                check(it.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "recordingState=${it.recordingState}" }
            }
        } catch (t: Throwable) {
            release()
            throw t
        }
        Log.i(TAG, "app mix: uid $uid looped back at ${sampleRate}Hz")
        return OutputAudioShell.Source(record) {
            release()
            Log.i(TAG, "app mix: uid $uid released")
        }
    }
}
