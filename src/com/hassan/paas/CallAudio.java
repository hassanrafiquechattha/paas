package com.hassan.paas;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Voice call audio: mic 16 kHz mono -> IMA-ADPCM (64 kbps) -> encrypted
 * frames out; frames in -> jitter buffer (~140 ms) -> speaker.
 */
final class CallAudio {
    interface Sender { boolean send(byte[] adpcm); }

    private static final int RATE = 24000;
    private static final int FRAME = 480; // 20 ms of audio per frame

    private final Sender sender;
    private final Adpcm encoder = new Adpcm();
    private final Adpcm decoder = new Adpcm();
    private final LinkedBlockingQueue<short[]> jitter = new LinkedBlockingQueue<>();
    private volatile boolean running;
    volatile boolean muted;
    private AudioRecord record;
    private AudioTrack track;

    CallAudio(Sender sender) { this.sender = sender; }

    void start() {
        running = true;
        new Thread(this::capture, "call-mic").start();
        new Thread(this::playback, "call-speaker").start();
    }

    void stop() {
        running = false;
        if (record != null) record.stop();
        if (track != null) { track.pause(); track.flush(); track.stop(); }
    }

    /** One encrypted-channel audio frame arrived; queue it for playback. */
    void offer(byte[] adpcm) {
        if (running && jitter.size() < 50) jitter.offer(decoder.decode(adpcm));
    }

    private void capture() {
        int min = AudioRecord.getMinBufferSize(RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        record = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(min, FRAME * 4));
        // Echo cancellation + noise suppression where the phone supports them.
        if (AcousticEchoCanceler.isAvailable()) {
            AcousticEchoCanceler.create(record.getAudioSessionId()).setEnabled(true);
        }
        if (NoiseSuppressor.isAvailable()) {
            NoiseSuppressor.create(record.getAudioSessionId()).setEnabled(true);
        }
        record.startRecording();
        short[] buf = new short[FRAME];
        short[] silence = new short[FRAME];
        while (running) {
            int n = record.read(buf, 0, FRAME);
            if (n <= 0) continue;
            // Mic gain x2 with soft clipping: phone mics record quiet.
            for (int i = 0; i < n; i++) {
                int v = buf[i] * 2;
                buf[i] = (short) Math.max(-32768, Math.min(32767, v));
            }
            // Muted: send encoded silence so the peer's timing stays smooth.
            sender.send(encoder.encode(muted ? silence : buf, n));
        }
        record.release();
    }

    private void playback() {
        int min = AudioTrack.getMinBufferSize(RATE,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(min, FRAME * 8))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        track.setVolume(1.0f);
        track.play();
        // Pre-buffer ~140 ms so Bluetooth jitter does not chop the voice.
        try {
            for (int i = 0; i < 7 && running; i++) {
                short[] frame = jitter.poll(500, TimeUnit.MILLISECONDS);
                if (frame != null) track.write(frame, 0, frame.length);
            }
            while (running) {
                short[] frame = jitter.poll(200, TimeUnit.MILLISECONDS);
                if (frame != null) track.write(frame, 0, frame.length);
            }
        } catch (InterruptedException ignored) {
        }
        track.release();
    }
}
