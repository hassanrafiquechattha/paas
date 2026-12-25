package com.hassan.paas;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Vibrator;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.media.ToneGenerator;
import android.provider.OpenableColumns;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * ChatFast Nearby: Bluetooth chat, file transfer and voice calls between
 * two paired phones with no internet. Every session is end-to-end
 * encrypted (ephemeral ECDH + AES-256-GCM); compare the safety number
 * aloud. Frame types: 1 text, 2-4 file, 5 call request, 6 accept,
 * 7 reject, 8 end, 9 call audio (IMA-ADPCM), 10 text delivered ack.
 * Old versions ignore type 10, so acks degrade gracefully.
 */
public class MainActivity extends Activity {
    private static final UUID SERVICE =
            UUID.fromString("c7a7fa57-6e61-7262-7900-000000000001");
    private static final int PICK_FILE = 7;
    private static final int GREEN = 0xFF0B3D2E;
    private static final int GREEN_LIGHT = 0xFF128C7E;
    private static final int CREAM = 0xFFF4F1EA;

    private TextView status;
    private LinearLayout contactsBox;
    private LinearLayout chatBox;
    private ScrollView chatScroll;
    private FrameLayout callOverlay;
    private TextView callAvatar;
    private TextView callName;
    private TextView callState;
    private LinearLayout incomingButtons;
    private LinearLayout inCallButtons;
    private Button muteButton;
    private Button speakerButton;
    private boolean speakerOn = true;
    private Ringtone ringtone;
    private Vibrator vibrator;
    private ToneGenerator ringback;
    private final List<BluetoothDevice> bonded = new ArrayList<>();
    private final Set<String> nearbyFound = new HashSet<>();
    private final java.util.Map<String, BluetoothDevice> foundDevices =
            new java.util.LinkedHashMap<>();
    private BluetoothAdapter adapter;
    private volatile DataOutputStream out;
    private volatile Crypto crypto;
    private volatile String peerName = "";
    private volatile boolean pendingCall;   // call once handshake finishes
    private volatile boolean inCall;
    private volatile boolean calling;       // outgoing, waiting for accept
    private CallAudio callAudio;
    private long callStartedAt;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private File incomingFile;
    private FileOutputStream incomingStream;
    private long incomingExpected;
    private long incomingGot;
    private volatile boolean fileSending;
    private final Deque<Long> connectTimes = new ArrayDeque<>();
    private final Deque<TextView> pendingAcks = new ArrayDeque<>();
    private final Object sendOrder = new Object(); // text order = ack order

    // Live discovery: every found device shows at once, bonded or not.
    private final BroadcastReceiver foundReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            String action = intent.getAction();
            if (BluetoothDevice.ACTION_FOUND.equals(action)) {
                BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d != null) {
                    nearbyFound.add(d.getAddress());
                    foundDevices.put(d.getAddress(), d);
                    refreshContacts();
                }
            } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(action)) {
                toast("Scan khatam — " + foundDevices.size() + " device mile");
                refreshContacts();
            } else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(action)
                    || BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
                refreshContacts();
            }
        }
    };

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radiusDp));
        return bg;
    }

    private TextView avatar(String name, int sizeDp, int textSp) {
        TextView a = new TextView(this);
        String initial = (name == null || name.trim().isEmpty())
                ? "?" : name.trim().substring(0, 1).toUpperCase();
        a.setText(initial);
        a.setTextColor(Color.WHITE);
        a.setTextSize(textSp);
        a.setTypeface(Typeface.DEFAULT_BOLD);
        a.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(GREEN_LIGHT);
        a.setBackground(circle);
        a.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return a;
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        adapter = BluetoothAdapter.getDefaultAdapter();
        getWindow().setStatusBarColor(GREEN);
        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothDevice.ACTION_FOUND);
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        filter.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        registerReceiver(foundReceiver, filter);

        FrameLayout frame = new FrameLayout(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(CREAM);
        frame.addView(root);

        // --- App bar: logo mark + title + status line ---
        LinearLayout appBar = new LinearLayout(this);
        appBar.setOrientation(LinearLayout.HORIZONTAL);
        appBar.setGravity(Gravity.CENTER_VERTICAL);
        appBar.setBackgroundColor(GREEN);
        appBar.setPadding(dp(16), dp(14), dp(16), dp(14));
        TextView logo = avatar("P", 44, 22);
        appBar.addView(logo);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, 0, 0);
        TextView title = new TextView(this);
        title.setText("Paas");
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.WHITE);
        titles.addView(title);
        status = new TextView(this);
        status.setTextSize(13);
        status.setTextColor(0xFFBFE3D8);
        titles.addView(status);
        appBar.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(appBar);

        // --- Actions ---
        LinearLayout actions = new LinearLayout(this);
        actions.setPadding(dp(12), dp(10), dp(12), 0);
        Button visible = pillButton("Mujhe visible karo", GREEN_LIGHT);
        visible.setOnClickListener(v -> {
            ensurePermissions();
            Intent d = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
            d.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300);
            startActivity(d);
            listen();
        });
        actions.addView(visible, new LinearLayout.LayoutParams(0, -2, 1));
        Button scan = pillButton("Scan — kaun paas hai", GREEN);
        scan.setOnClickListener(v -> startScan());
        actions.addView(scan, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(actions);

        TextView contactsTitle = new TextView(this);
        contactsTitle.setText("Paired contacts");
        contactsTitle.setTextSize(16);
        contactsTitle.setTypeface(Typeface.DEFAULT_BOLD);
        contactsTitle.setTextColor(GREEN);
        contactsTitle.setPadding(dp(20), dp(14), dp(20), dp(6));
        root.addView(contactsTitle);
        contactsBox = new LinearLayout(this);
        contactsBox.setOrientation(LinearLayout.VERTICAL);
        contactsBox.setPadding(dp(12), 0, dp(12), dp(4));
        ScrollView contactsScroll = new ScrollView(this);
        contactsScroll.addView(contactsBox);
        root.addView(contactsScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        // --- Chat bubbles ---
        chatBox = new LinearLayout(this);
        chatBox.setOrientation(LinearLayout.VERTICAL);
        chatBox.setPadding(dp(12), dp(8), dp(12), dp(8));
        chatScroll = new ScrollView(this);
        chatScroll.setBackgroundColor(0xFFE7DFD3);
        chatScroll.addView(chatBox);
        root.addView(chatScroll, new LinearLayout.LayoutParams(-1, 0, 2));

        // --- Rounded composer ---
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(8), dp(10), dp(10));
        row.setBackgroundColor(CREAM);
        EditText input = new EditText(this);
        input.setHint("Message likho (encrypted)");
        input.setBackground(rounded(Color.WHITE, 24));
        input.setPadding(dp(18), dp(10), dp(18), dp(10));
        row.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
        Button file = pillButton("File", GREEN);
        file.setOnClickListener(v -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.setType("*/*");
            startActivityForResult(pick, PICK_FILE);
        });
        row.addView(file);
        Button send = pillButton("Send", GREEN_LIGHT);
        send.setOnClickListener(v -> {
            String text = input.getText().toString().trim();
            if (!text.isEmpty()) {
                input.setText("");
                TextView bubble = addMessage(text + "  \u2026", 1); // optimistic
                new Thread(() -> {
                    boolean ok;
                    synchronized (sendOrder) {
                        ok = sendFrame(1, text.getBytes(StandardCharsets.UTF_8));
                        if (ok) synchronized (pendingAcks) { pendingAcks.add(bubble); }
                    }
                    runOnUiThread(() -> {
                        // Ack may beat this; only replace the pending marker.
                        if (bubble.getText().toString().endsWith("  \u2026")) {
                            bubble.setText(text + (ok ? "  \u2713"
                                    : "  \u2717 failed, dobara bhejo"));
                        }
                    });
                }).start();
            }
        });
        row.addView(send);
        root.addView(row);

        // --- Full-screen call overlay ---
        callOverlay = new FrameLayout(this);
        callOverlay.setBackgroundColor(GREEN);
        callOverlay.setVisibility(View.GONE);
        LinearLayout callRoot = new LinearLayout(this);
        callRoot.setOrientation(LinearLayout.VERTICAL);
        callRoot.setGravity(Gravity.CENTER_HORIZONTAL);
        callRoot.setPadding(dp(24), dp(64), dp(24), dp(48));
        callAvatar = avatar("?", 120, 52);
        callRoot.addView(callAvatar);
        callName = new TextView(this);
        callName.setTextColor(Color.WHITE);
        callName.setTextSize(30);
        callName.setTypeface(Typeface.DEFAULT_BOLD);
        callName.setGravity(Gravity.CENTER);
        callName.setPadding(0, dp(20), 0, dp(6));
        callRoot.addView(callName);
        callState = new TextView(this);
        callState.setTextColor(0xFFBFE3D8);
        callState.setTextSize(17);
        callState.setGravity(Gravity.CENTER);
        callRoot.addView(callState);
        TextView encrypted = new TextView(this);
        encrypted.setText("End-to-end encrypted call");
        encrypted.setTextColor(0xFF8FB8AB);
        encrypted.setTextSize(13);
        encrypted.setGravity(Gravity.CENTER);
        encrypted.setPadding(0, dp(8), 0, 0);
        callRoot.addView(encrypted);

        View spacer = new View(this);
        callRoot.addView(spacer, new LinearLayout.LayoutParams(-1, 0, 1));

        incomingButtons = new LinearLayout(this);
        incomingButtons.setGravity(Gravity.CENTER);
        incomingButtons.addView(roundCallButton("Reject", 0xFFB3261E,
                v -> answerCall(false)));
        incomingButtons.addView(roundCallButton("Accept", 0xFF1FA855,
                v -> answerCall(true)));
        callRoot.addView(incomingButtons);

        inCallButtons = new LinearLayout(this);
        inCallButtons.setGravity(Gravity.CENTER);
        muteButton = roundCallButton("Mute", 0xFF37574C, v -> {
            if (callAudio != null) {
                callAudio.muted = !callAudio.muted;
                muteButton.setText(callAudio.muted ? "Unmute" : "Mute");
            }
        });
        speakerButton = roundCallButton("Speaker", 0xFF37574C, v -> {
            speakerOn = !speakerOn;
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) am.setSpeakerphoneOn(speakerOn);
            speakerButton.setText(speakerOn ? "Speaker" : "Earpiece");
        });
        inCallButtons.addView(muteButton);
        inCallButtons.addView(roundCallButton("End", 0xFFB3261E,
                v -> endCall(true)));
        inCallButtons.addView(speakerButton);
        callRoot.addView(inCallButtons);
        callOverlay.addView(callRoot);
        frame.addView(callOverlay);

        setContentView(frame);
        ensurePermissions();
        refreshContacts();
        listen();
        setStatus("Ready — paired contact par Msg ya Call dabao. "
                + "Doosra phone bhi Paas khole, bas.");
    }

    @Override protected void onResume() {
        super.onResume();
        refreshContacts();
        listen();
    }

    @Override public void onRequestPermissionsResult(
            int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        refreshContacts();
    }

    private void startScan() {
        ensurePermissions();
        if (adapter == null || !adapter.isEnabled()) {
            toast("Bluetooth on karo, phir Scan dabao");
            return;
        }
        // Android 9: discovery results need Location services ON too.
        android.location.LocationManager lm = (android.location.LocationManager)
                getSystemService(Context.LOCATION_SERVICE);
        if (Build.VERSION.SDK_INT < 31 && lm != null
                && !lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)
                && !lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)) {
            toast("Location (GPS) on karo — Android scan ke liye mangta hai");
            startActivity(new Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS));
            return;
        }
        nearbyFound.clear();
        foundDevices.clear();
        refreshContacts();
        adapter.cancelDiscovery();
        boolean started = adapter.startDiscovery();
        toast(started ? "Scan chal raha hai…" : "Scan start nahi hua, dobara dabao");
        timer.postDelayed(this::refreshContacts, 15000);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        stopRinging();
        try { unregisterReceiver(foundReceiver); } catch (Exception ignored) {}
        if (adapter != null) adapter.cancelDiscovery();
    }

    private Button pillButton(String text, int color) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(60);
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(8, 8, 8, 8);
        b.setLayoutParams(lp);
        return b;
    }

    private Button roundCallButton(String text, int color,
                                   View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(15);
        b.setAllCaps(false);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(color);
        b.setBackground(circle);
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(dp(84), dp(84));
        lp.setMargins(dp(14), dp(10), dp(14), dp(10));
        b.setLayoutParams(lp);
        b.setOnClickListener(click);
        return b;
    }

    /** Paired devices as contacts, each with Msg and Call. */
    private void refreshContacts() {
        runOnUiThread(() -> {
            contactsBox.removeAllViews();
            bonded.clear();
            if (adapter != null && adapter.getBondedDevices() != null) {
                bonded.addAll(adapter.getBondedDevices());
            }
            if (bonded.isEmpty()) {
                LinearLayout empty = new LinearLayout(this);
                empty.setOrientation(LinearLayout.VERTICAL);
                empty.setBackground(rounded(Color.WHITE, 16));
                empty.setPadding(dp(20), dp(18), dp(20), dp(18));
                TextView head = new TextView(this);
                head.setText("Abhi koi paired phone nahi");
                head.setTextSize(17);
                head.setTypeface(Typeface.DEFAULT_BOLD);
                head.setTextColor(GREEN);
                empty.addView(head);
                TextView steps = new TextView(this);
                steps.setText("1) Dono phones ki Bluetooth settings mein ek doosre ko pair karo.\n"
                        + "2) Dono par Paas kholo.\n"
                        + "3) Yahan contact aayega — Msg ya Call dabao, bina internet.");
                steps.setTextSize(14);
                steps.setTextColor(0xFF555555);
                steps.setPadding(0, dp(8), 0, 0);
                empty.addView(steps);
                contactsBox.addView(empty);
                return;
            }
            for (BluetoothDevice device : bonded) {
                boolean near = nearbyFound.contains(device.getAddress());
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.HORIZONTAL);
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setBackground(rounded(Color.WHITE, 16));
                card.setPadding(dp(14), dp(12), dp(10), dp(12));
                LinearLayout.LayoutParams cardLp =
                        new LinearLayout.LayoutParams(-1, -2);
                cardLp.setMargins(0, dp(4), 0, dp(4));
                card.setLayoutParams(cardLp);
                card.addView(avatar(device.getName(), 52, 22));
                LinearLayout texts = new LinearLayout(this);
                texts.setOrientation(LinearLayout.VERTICAL);
                texts.setPadding(dp(12), 0, dp(6), 0);
                TextView name = new TextView(this);
                name.setText(device.getName() == null
                        ? device.getAddress() : device.getName());
                name.setTextSize(17);
                name.setTypeface(Typeface.DEFAULT_BOLD);
                name.setTextColor(0xFF1A1A1A);
                texts.addView(name);
                TextView presence = new TextView(this);
                presence.setText(near ? "\u25CF paas hai" : "\u25CF range se bahar / scan karo");
                presence.setTextSize(13);
                presence.setTextColor(near ? 0xFF1FA855 : 0xFF999999);
                texts.addView(presence);
                card.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
                Button msg = pillButton("Msg", GREEN_LIGHT);
                msg.setOnClickListener(v -> {
                    ensurePermissions();
                    if (out == null) connect(device, false);
                    else toast("Connected hai — neeche message likho");
                });
                card.addView(msg);
                Button call = pillButton("Call", GREEN);
                call.setOnClickListener(v -> {
                    ensurePermissions();
                    if (!ensureMic()) return;
                    if (out == null) connect(device, true);
                    else startOutgoingCall();
                });
                card.addView(call);
                contactsBox.addView(card);
            }
        });
    }

    private void ensurePermissions() {
        List<String> ask = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            for (String p : new String[]{"android.permission.BLUETOOTH_CONNECT",
                    "android.permission.BLUETOOTH_SCAN",
                    "android.permission.BLUETOOTH_ADVERTISE"}) {
                if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) ask.add(p);
            }
        } else if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                        != PackageManager.PERMISSION_GRANTED) {
            ask.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (!ask.isEmpty()) requestPermissions(ask.toArray(new String[0]), 1);
        if (adapter != null && !adapter.isEnabled()) {
            startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
        }
    }

    private boolean ensureMic() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) return true;
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 2);
        toast("Mic permission do, phir Call dabao");
        return false;
    }

    private volatile boolean listening;

    /** Always-on listener: app khulte hi doosra phone connect kar sakta hai. */
    private void listen() {
        if (listening || adapter == null) return;
        listening = true;
        new Thread(() -> {
            while (listening) {
                try (BluetoothServerSocket server =
                             adapter.listenUsingRfcommWithServiceRecord("Paas", SERVICE)) {
                    BluetoothSocket socket = server.accept();
                    peerName = socket.getRemoteDevice().getName();
                    serve(socket); // blocks until disconnect, then listen again
                } catch (Exception e) {
                    try { Thread.sleep(2000); } catch (InterruptedException ignored) {}
                }
            }
        }, "paas-listen").start();
    }

    private void connect(BluetoothDevice device, boolean callAfter) {
        pendingCall = callAfter;
        peerName = device.getName();
        setStatus("Connecting to " + peerName + "…");
        new Thread(() -> {
            // Circuit-breaker style: 3 tries, 1 s / 2 s backoff, 15 s cap each
            // (BluetoothSocket.connect() has no timeout of its own).
            for (int attempt = 1; attempt <= 3; attempt++) {
                BluetoothSocket socket = null;
                java.util.concurrent.atomic.AtomicBoolean done =
                        new java.util.concurrent.atomic.AtomicBoolean();
                try {
                    adapter.cancelDiscovery();
                    socket = device.createRfcommSocketToServiceRecord(SERVICE);
                    final BluetoothSocket s = socket;
                    new Thread(() -> {
                        try { Thread.sleep(15000); } catch (InterruptedException ignored) {}
                        if (!done.get()) try { s.close(); } catch (Exception ignored) {}
                    }).start();
                    long t0 = System.currentTimeMillis();
                    socket.connect();
                    done.set(true);
                    recordConnect(System.currentTimeMillis() - t0);
                    serve(socket);
                    return;
                } catch (Exception e) {
                    done.set(true);
                    Log.i("Paas", "connect_fail attempt=" + attempt
                            + " err=" + e.getClass().getSimpleName());
                    if (socket != null) try { socket.close(); } catch (Exception ignored) {}
                    if (attempt < 3) {
                        setStatus("Connect nahi hua, dobara try " + (attempt + 1) + "/3…");
                        try { Thread.sleep(attempt * 1000L); }
                        catch (InterruptedException ignored) {}
                    } else {
                        pendingCall = false;
                        setStatus("Connect failed: " + e.getMessage()
                                + " — doosra phone par Paas khula hai?");
                    }
                }
            }
        }).start();
    }

    /** Structured log only: timings and event names, never message contents. */
    private void recordConnect(long ms) {
        synchronized (connectTimes) {
            connectTimes.addLast(ms);
            while (connectTimes.size() > 20) connectTimes.removeFirst();
            List<Long> sorted = new ArrayList<>(connectTimes);
            Collections.sort(sorted);
            long p95 = sorted.get((int) Math.ceil(sorted.size() * 0.95) - 1);
            Log.i("Paas", "connect_ms=" + ms + " p95_ms=" + p95
                    + " n=" + sorted.size());
        }
    }

    /** Handshake, then the encrypted frame loop. Worker thread. */
    private void serve(BluetoothSocket socket) {
        try {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream output = new DataOutputStream(socket.getOutputStream());
            // Handshake must finish in 10 s or the socket is closed: a silent
            // nearby device must not hold the listener forever.
            java.util.concurrent.atomic.AtomicBoolean handshaken =
                    new java.util.concurrent.atomic.AtomicBoolean();
            new Thread(() -> {
                try { Thread.sleep(10000); } catch (InterruptedException ignored) {}
                if (!handshaken.get()) try { socket.close(); } catch (Exception ignored) {}
            }).start();
            Crypto session = new Crypto();
            byte[] mine = session.publicKey();
            output.writeInt(mine.length);
            output.write(mine);
            output.flush();
            int keyLen = in.readInt();
            if (keyLen < 1 || keyLen > 1024) throw new IOException("bad key size");
            byte[] peer = new byte[keyLen];
            in.readFully(peer);
            String safety = session.handshake(peer);
            handshaken.set(true);
            crypto = session;
            out = output;
            Log.i("Paas", "connected encrypted=1");
            setStatus("Connected + encrypted: " + peerName
                    + "\nSafety number (bol kar milao): " + safety);
            if (pendingCall) {
                pendingCall = false;
                startOutgoingCall();
            }
            LinkedHashSet<Integer> seen = new LinkedHashSet<>(); // anti-replay
            long windowStart = System.currentTimeMillis();
            int windowFrames = 0;
            while (true) {
                int len = in.readInt();
                // Cap before allocating: file chunks are 16 KB, audio ~240 B.
                if (len < 29 || len > 262144) throw new IOException("bad frame size");
                byte[] frame = new byte[len];
                in.readFully(frame);
                long now = System.currentTimeMillis();
                if (now - windowStart >= 1000) { windowStart = now; windowFrames = 0; }
                // Call audio is 50 frames/s; 150/s leaves room, stops floods.
                if (++windowFrames > 150) throw new IOException("rate limit");
                // Identical ciphertext again = replay (fresh IV every send).
                if (!seen.add(Arrays.hashCode(frame))) {
                    Log.i("Paas", "replay_frame_dropped");
                    continue;
                }
                if (seen.size() > 512) seen.remove(seen.iterator().next());
                handle(session.decrypt(frame));
            }
        } catch (Exception e) {
            Log.i("Paas", "disconnected err=" + e.getClass().getSimpleName());
            dropPartialFile();
            endCall(false);
            out = null;
            crypto = null;
            synchronized (pendingAcks) { pendingAcks.clear(); }
            setStatus("Disconnected: " + e.getMessage());
        }
    }

    /** Disconnect mid-file: close and delete the partial, never claim saved. */
    private void dropPartialFile() {
        if (incomingStream == null) return;
        try { incomingStream.close(); } catch (Exception ignored) {}
        incomingStream = null;
        if (incomingFile != null && incomingFile.delete()) {
            addMessage("File adhoori reh gayi — delete kar di", 2);
        }
        incomingFile = null;
    }

    // --- Call signaling + audio ---

    private void startOutgoingCall() {
        calling = true;
        showCallUi("Calling… ghanti baj rahi hai", 1);
        startRingback();
        new Thread(() -> sendFrame(5, new byte[0])).start();
    }

    private void answerCall(boolean accept) {
        if (accept && !ensureMic()) return;
        new Thread(() -> sendFrame(accept ? 6 : 7, new byte[0])).start();
        stopRinging();
        if (accept) beginCallAudio();
        else hideCallPanel();
    }

    private void beginCallAudio() {
        // Loudspeaker routing: voice-communication usage alone lands on the
        // quiet earpiece on Samsung phones.
        android.media.AudioManager am = (android.media.AudioManager)
                getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            am.setMode(android.media.AudioManager.MODE_IN_COMMUNICATION);
            am.setSpeakerphoneOn(true);
            am.setStreamVolume(android.media.AudioManager.STREAM_VOICE_CALL,
                    am.getStreamMaxVolume(android.media.AudioManager.STREAM_VOICE_CALL), 0);
        }
        inCall = true;
        calling = false;
        callStartedAt = System.currentTimeMillis();
        callAudio = new CallAudio(adpcm -> sendFrame(9, adpcm));
        callAudio.start();
        stopRinging();
        showCallUi("00:00", 2);
        timer.postDelayed(this::tickTimer, 1000);
    }

    private void tickTimer() {
        if (!inCall) return;
        long secs = (System.currentTimeMillis() - callStartedAt) / 1000;
        runOnUiThread(() -> callState.setText(String.format(
                "%02d:%02d", secs / 60, secs % 60)));
        timer.postDelayed(this::tickTimer, 1000);
    }

    private void endCall(boolean notify) {
        stopRinging();
        if (notify && (inCall || calling)) {
            new Thread(() -> sendFrame(8, new byte[0])).start();
        }
        inCall = false;
        calling = false;
        if (callAudio != null) { callAudio.stop(); callAudio = null; }
        android.media.AudioManager am = (android.media.AudioManager)
                getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            am.setSpeakerphoneOn(false);
            am.setMode(android.media.AudioManager.MODE_NORMAL);
        }
        hideCallPanel();
    }

    /** mode: 0 incoming, 1 outgoing, 2 in call. */
    private void showCallUi(String state, int mode) {
        runOnUiThread(() -> {
            String initial = (peerName == null || peerName.trim().isEmpty())
                    ? "?" : peerName.trim().substring(0, 1).toUpperCase();
            callAvatar.setText(initial);
            callName.setText(peerName);
            callState.setText(state);
            incomingButtons.setVisibility(mode == 0 ? View.VISIBLE : View.GONE);
            inCallButtons.setVisibility(mode == 0 ? View.GONE : View.VISIBLE);
            muteButton.setText("Mute");
            speakerOn = true;
            speakerButton.setText("Speaker");
            if (callOverlay.getVisibility() != View.VISIBLE) {
                callOverlay.setAlpha(0f);
                callOverlay.setVisibility(View.VISIBLE);
                callOverlay.animate().alpha(1f).setDuration(200).start();
            }
            callOverlay.bringToFront();
        });
    }

    private void hideCallPanel() {
        runOnUiThread(() -> callOverlay.setVisibility(View.GONE));
    }

    // --- Ringing: incoming ringtone + vibration, outgoing ringback ---

    private void startIncomingRing() {
        runOnUiThread(() -> {
            try {
                android.net.Uri uri = RingtoneManager.getDefaultUri(
                        RingtoneManager.TYPE_RINGTONE);
                ringtone = RingtoneManager.getRingtone(this, uri);
                if (ringtone != null) ringtone.play();
            } catch (Exception ignored) {}
            try {
                vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
                if (vibrator != null) {
                    vibrator.vibrate(new long[]{0, 600, 400, 600, 1000}, 0);
                }
            } catch (Exception ignored) {}
        });
    }

    private void startRingback() {
        runOnUiThread(() -> {
            try {
                ringback = new ToneGenerator(AudioManager.STREAM_VOICE_CALL, 80);
                ringback.startTone(ToneGenerator.TONE_SUP_RINGTONE);
            } catch (Exception ignored) {}
        });
    }

    /** Safe to call on every exit path, repeatedly. */
    private void stopRinging() {
        runOnUiThread(() -> {
            try { if (ringtone != null) ringtone.stop(); } catch (Exception ignored) {}
            ringtone = null;
            try { if (vibrator != null) vibrator.cancel(); } catch (Exception ignored) {}
            vibrator = null;
            try {
                if (ringback != null) { ringback.stopTone(); ringback.release(); }
            } catch (Exception ignored) {}
            ringback = null;
        });
    }

    // --- Frames ---

    private void handle(byte[] payload) throws Exception {
        if (payload.length == 0) return;
        int type = payload[0];
        if (type == 1) {
            addMessage(new String(payload, 1, payload.length - 1,
                    StandardCharsets.UTF_8), 0);
            new Thread(() -> sendFrame(10, new byte[0])).start(); // delivered ack
        } else if (type == 10) { // peer got our oldest unacked text
            TextView bubble;
            synchronized (pendingAcks) { bubble = pendingAcks.pollFirst(); }
            if (bubble != null) runOnUiThread(() -> {
                String t = bubble.getText().toString();
                if (t.endsWith("  \u2713") || t.endsWith("  \u2026")) {
                    bubble.setText(t.substring(0, t.length() - 1) + "\u2713\u2713");
                }
            });
        } else if (type == 2) {
            String meta = new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8);
            int split = meta.lastIndexOf('\n');
            long size;
            try { size = Long.parseLong(meta.substring(split + 1)); }
            catch (Exception e) { size = -1; }
            if (split <= 0 || size < 0 || size > 1000000000L) {
                addMessage("File reject: size theek nahi", 2);
                return;
            }
            dropPartialFile(); // a new file supersedes any unfinished one
            String name = new File(meta.substring(0, split)).getName();
            if (name.isEmpty() || name.equals(".") || name.equals("..")) name = "file";
            File dir = getExternalFilesDir(null);
            incomingFile = new File(dir, name);
            for (int i = 1; incomingFile.exists(); i++) { // never overwrite
                int dot = name.lastIndexOf('.');
                String alt = dot > 0 ? name.substring(0, dot) + " (" + i + ")"
                        + name.substring(dot) : name + " (" + i + ")";
                incomingFile = new File(dir, alt);
            }
            incomingExpected = size;
            incomingGot = 0;
            incomingStream = new FileOutputStream(incomingFile);
            addMessage("File aa rahi hai: " + incomingFile.getName()
                    + " (" + size + " bytes)", 2);
        } else if (type == 3 && incomingStream != null) {
            int chunk = payload.length - 1;
            if (incomingGot + chunk > incomingExpected) { // more than promised
                dropPartialFile();
                addMessage("File size mismatch — delete kar di", 2);
                return;
            }
            incomingStream.write(payload, 1, chunk);
            incomingGot += chunk;
            if (incomingGot == incomingExpected) finishIncoming();
        } else if (type == 4 && incomingStream != null) {
            finishIncoming();
        } else if (type == 5) { // incoming call
            showCallUi("Paas call aa rahi hai…", 0);
            startIncomingRing();
        } else if (type == 6) { // accepted
            beginCallAudio();
        } else if (type == 7) { // rejected
            calling = false;
            stopRinging();
            hideCallPanel();
            toast("Call reject ho gayi");
        } else if (type == 8) { // ended
            endCall(false);
            addMessage("Call khatam", 2);
        } else if (type == 9 && callAudio != null) { // audio
            byte[] adpcm = new byte[payload.length - 1];
            System.arraycopy(payload, 1, adpcm, 0, adpcm.length);
            callAudio.offer(adpcm);
        }
    }

    /** Saved only when received bytes exactly match the promised size. */
    private void finishIncoming() throws Exception {
        incomingStream.close();
        incomingStream = null;
        if (incomingGot == incomingExpected) {
            Log.i("Paas", "file_saved bytes=" + incomingGot);
            addMessage("File saved: " + incomingFile.getAbsolutePath(), 2);
        } else {
            incomingFile.delete();
            addMessage("File adhoori (" + incomingGot + "/" + incomingExpected
                    + " bytes) — delete kar di, dobara bhejo", 2);
        }
        incomingFile = null;
    }

    private boolean sendFrame(int type, byte[] body) {
        if (out == null || crypto == null) {
            runOnUiThread(() -> toast("Connected nahi hai — pehle contact par Msg/Call"));
            return false;
        }
        try {
            byte[] payload = new byte[body.length + 1];
            payload[0] = (byte) type;
            System.arraycopy(body, 0, payload, 1, body.length);
            byte[] frame = crypto.encrypt(payload);
            synchronized (out) {
                out.writeInt(frame.length);
                out.write(frame);
                out.flush();
            }
        } catch (Exception e) {
            setStatus("Send failed: " + e.getMessage());
            return false;
        }
        return true;
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_FILE || result != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (fileSending) { toast("Ek file pehle se ja rahi hai"); return; }
        fileSending = true;
        new Thread(() -> {
            try {
                String name = "file";
                long size = -1;
                try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
                    if (c != null && c.moveToFirst()) {
                        name = c.getString(c.getColumnIndexOrThrow(
                                OpenableColumns.DISPLAY_NAME));
                        size = c.getLong(c.getColumnIndexOrThrow(OpenableColumns.SIZE));
                    }
                }
                if (size < 0) {
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        size = 0;
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) size += n;
                    }
                }
                if (!sendFrame(2, (name + "\n" + size)
                        .getBytes(StandardCharsets.UTF_8))) {
                    throw new IOException("not connected");
                }
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        byte[] chunk = new byte[n];
                        System.arraycopy(buf, 0, chunk, 0, n);
                        if (!sendFrame(3, chunk)) {
                            throw new IOException("connection toot gayi");
                        }
                    }
                }
                if (!sendFrame(4, new byte[0])) {
                    throw new IOException("connection toot gayi");
                }
                Log.i("Paas", "file_sent bytes=" + size);
                addMessage("File bheji: " + name, 2);
            } catch (Exception e) {
                setStatus("File send failed: " + e.getMessage());
            } finally {
                fileSending = false;
            }
        }).start();
    }

    private void setStatus(String text) {
        runOnUiThread(() -> status.setText(text));
    }

    /** kind: 1 = mine (right, green), 0 = theirs (left, white), 2 = system.
     *  Returns the bubble when already on the UI thread, else null. */
    private TextView addMessage(String text, int kind) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runOnUiThread(() -> addMessage(text, kind));
            return null;
        }
        {
            TextView bubble = new TextView(this);
            bubble.setText(text);
            bubble.setTextSize(15);
            bubble.setPadding(dp(14), dp(9), dp(14), dp(9));
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(-2, -2);
            lp.setMargins(dp(6), dp(3), dp(6), dp(3));
            if (kind == 1) {
                bubble.setBackground(rounded(0xFFD9F2C2, 16));
                bubble.setTextColor(0xFF14301F);
                lp.gravity = Gravity.END;
            } else if (kind == 0) {
                bubble.setBackground(rounded(Color.WHITE, 16));
                bubble.setTextColor(0xFF1A1A1A);
                lp.gravity = Gravity.START;
            } else {
                bubble.setBackground(rounded(0xFFD8E6E0, 12));
                bubble.setTextColor(GREEN);
                bubble.setTextSize(12);
                lp.gravity = Gravity.CENTER_HORIZONTAL;
            }
            bubble.setLayoutParams(lp);
            chatBox.addView(bubble);
            chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
            return bubble;
        }
    }

    private void toast(String text) {
        runOnUiThread(() -> Toast.makeText(this, text, Toast.LENGTH_SHORT).show());
    }
}
