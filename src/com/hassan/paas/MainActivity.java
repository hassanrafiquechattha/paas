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
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * ChatFast Nearby: Bluetooth chat, file transfer and voice calls between
 * two paired phones with no internet. Every session is end-to-end
 * encrypted (ephemeral ECDH + AES-256-GCM); compare the safety number
 * aloud. Frame types: 1 text, 2-4 file, 5 call request, 6 accept,
 * 7 reject, 8 end, 9 call audio (IMA-ADPCM).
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
    private LinearLayout callPanel;
    private TextView callLabel;
    private Button muteButton;
    private ArrayAdapter<String> messages;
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
    private long incomingLeft;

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

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(CREAM);

        TextView header = new TextView(this);
        header.setText("Paas — bina internet, paas walon se baat");
        header.setTextSize(24);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setTextColor(Color.WHITE);
        header.setBackgroundColor(GREEN);
        header.setPadding(40, 36, 40, 8);
        root.addView(header);
        TextView sub = new TextView(this);
        sub.setText("Bina internet — Bluetooth par chat, file aur call. Sab encrypted.");
        sub.setTextColor(0xFFBFE3D8);
        sub.setBackgroundColor(GREEN);
        sub.setPadding(40, 0, 40, 32);
        root.addView(sub);

        status = new TextView(this);
        status.setPadding(40, 28, 40, 28);
        status.setBackgroundColor(Color.WHITE);
        status.setText("1) Dono phones Bluetooth settings mein pair karo.\n"
                + "2) Ek phone 'Wait' dabaye, doosra neeche contact par Msg ya Call.");
        root.addView(status);

        // Call panel: incoming (Accept/Reject) and in-call (Mute/End).
        callPanel = new LinearLayout(this);
        callPanel.setOrientation(LinearLayout.VERTICAL);
        callPanel.setPadding(40, 32, 40, 32);
        callPanel.setBackgroundColor(GREEN);
        callPanel.setVisibility(View.GONE);
        callLabel = new TextView(this);
        callLabel.setTextColor(Color.WHITE);
        callLabel.setTextSize(20);
        callLabel.setGravity(Gravity.CENTER);
        callPanel.addView(callLabel);
        LinearLayout callButtons = new LinearLayout(this);
        callButtons.setGravity(Gravity.CENTER);
        Button accept = pillButton("Accept", GREEN_LIGHT);
        accept.setOnClickListener(v -> answerCall(true));
        Button reject = pillButton("Reject", 0xFFB3261E);
        reject.setOnClickListener(v -> answerCall(false));
        muteButton = pillButton("Mute", 0xFF37574C);
        muteButton.setOnClickListener(v -> {
            if (callAudio != null) {
                callAudio.muted = !callAudio.muted;
                muteButton.setText(callAudio.muted ? "Unmute" : "Mute");
            }
        });
        Button end = pillButton("End call", 0xFFB3261E);
        end.setOnClickListener(v -> endCall(true));
        callButtons.addView(accept);
        callButtons.addView(reject);
        callButtons.addView(muteButton);
        callButtons.addView(end);
        callPanel.addView(callButtons);
        root.addView(callPanel);

        LinearLayout actions = new LinearLayout(this);
        actions.setPadding(24, 16, 24, 0);
        Button wait = pillButton("Wait for connection", GREEN_LIGHT);
        wait.setOnClickListener(v -> { ensurePermissions(); listen(); });
        actions.addView(wait, new LinearLayout.LayoutParams(0, -2, 1));
        Button scan = pillButton("Scan — kaun paas hai", GREEN);
        scan.setOnClickListener(v -> startScan());
        actions.addView(scan, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(actions);

        TextView contactsTitle = new TextView(this);
        contactsTitle.setText("Paired contacts");
        contactsTitle.setTypeface(Typeface.DEFAULT_BOLD);
        contactsTitle.setPadding(40, 24, 40, 8);
        root.addView(contactsTitle);
        contactsBox = new LinearLayout(this);
        contactsBox.setOrientation(LinearLayout.VERTICAL);
        ScrollView contactsScroll = new ScrollView(this);
        contactsScroll.addView(contactsBox);
        root.addView(contactsScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        ListView chat = new ListView(this);
        chat.setBackgroundColor(Color.WHITE);
        messages = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        chat.setAdapter(messages);
        root.addView(chat, new LinearLayout.LayoutParams(-1, 0, 2));

        LinearLayout row = new LinearLayout(this);
        row.setPadding(16, 8, 16, 16);
        EditText input = new EditText(this);
        input.setHint("Message (encrypted)");
        row.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
        Button send = pillButton("Send", GREEN_LIGHT);
        send.setOnClickListener(v -> {
            String text = input.getText().toString().trim();
            if (!text.isEmpty()) {
                input.setText("");
                new Thread(() -> {
                    if (sendFrame(1, text.getBytes(StandardCharsets.UTF_8))) {
                        addMessage("Me: " + text);
                    }
                }).start();
            }
        });
        row.addView(send);
        Button file = pillButton("File", GREEN);
        file.setOnClickListener(v -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.setType("*/*");
            startActivityForResult(pick, PICK_FILE);
        });
        row.addView(file);
        root.addView(row);
        setContentView(root);
        ensurePermissions();
        refreshContacts();
    }

    @Override protected void onResume() {
        super.onResume();
        refreshContacts();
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

    /** Paired devices as contacts, each with Msg and Call. */
    private void refreshContacts() {
        runOnUiThread(() -> {
            contactsBox.removeAllViews();
            bonded.clear();
            if (adapter != null && adapter.getBondedDevices() != null) {
                bonded.addAll(adapter.getBondedDevices());
            }
            if (bonded.isEmpty()) {
                TextView empty = new TextView(this);
                empty.setText("Koi paired phone nahi — pehle Settings mein pair karo.");
                empty.setPadding(40, 16, 40, 16);
                contactsBox.addView(empty);
                return;
            }
            for (BluetoothDevice device : bonded) {
                LinearLayout row = new LinearLayout(this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(32, 12, 16, 12);
                row.setBackgroundColor(Color.WHITE);
                TextView name = new TextView(this);
                boolean near = nearbyFound.contains(device.getAddress());
                name.setText(device.getName() + (near ? "  • paas hai ✓" : ""));
                name.setTextSize(17);
                row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
                Button msg = pillButton("Msg", GREEN_LIGHT);
                msg.setOnClickListener(v -> {
                    ensurePermissions();
                    if (out == null) connect(device, false);
                    else toast("Connected hai — neeche message likho");
                });
                row.addView(msg);
                Button call = pillButton("Call", GREEN);
                call.setOnClickListener(v -> {
                    ensurePermissions();
                    if (!ensureMic()) return;
                    if (out == null) connect(device, true);
                    else startOutgoingCall();
                });
                row.addView(call);
                contactsBox.addView(row);
            }
            // Live scan results, including unpaired phones.
            java.util.Set<String> bondedAddresses = new HashSet<>();
            for (BluetoothDevice d : bonded) bondedAddresses.add(d.getAddress());
            boolean headerShown = false;
            for (BluetoothDevice device : foundDevices.values()) {
                if (bondedAddresses.contains(device.getAddress())) continue;
                if (!headerShown) {
                    TextView head = new TextView(this);
                    head.setText("Scan mein mile (pair nahi)");
                    head.setTypeface(Typeface.DEFAULT_BOLD);
                    head.setPadding(40, 20, 40, 8);
                    contactsBox.addView(head);
                    headerShown = true;
                }
                LinearLayout row = new LinearLayout(this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(32, 12, 16, 12);
                row.setBackgroundColor(Color.WHITE);
                TextView name = new TextView(this);
                String label = device.getName();
                name.setText((label == null ? device.getAddress() : label) + "  • paas hai ✓");
                name.setTextSize(17);
                row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
                Button pair = pillButton("Pair + Msg", GREEN);
                pair.setOnClickListener(v -> {
                    ensurePermissions();
                    device.createBond();
                    toast("Pairing shuru — doosre phone par accept karo");
                    timer.postDelayed(this::refreshContacts, 4000);
                });
                row.addView(pair);
                contactsBox.addView(row);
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

    private void listen() {
        Intent discoverable = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
        discoverable.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300);
        startActivity(discoverable);
        setStatus("Waiting… doosra phone contact par Msg ya Call dabaye.");
        new Thread(() -> {
            try (BluetoothServerSocket server =
                         adapter.listenUsingRfcommWithServiceRecord("ChatFastNearby", SERVICE)) {
                BluetoothSocket socket = server.accept();
                peerName = socket.getRemoteDevice().getName();
                serve(socket);
            } catch (Exception e) {
                setStatus("Listen failed: " + e.getMessage());
            }
        }).start();
    }

    private void connect(BluetoothDevice device, boolean callAfter) {
        pendingCall = callAfter;
        peerName = device.getName();
        setStatus("Connecting to " + peerName + "…");
        new Thread(() -> {
            try {
                adapter.cancelDiscovery();
                BluetoothSocket socket =
                        device.createRfcommSocketToServiceRecord(SERVICE);
                socket.connect();
                serve(socket);
            } catch (Exception e) {
                pendingCall = false;
                setStatus("Connect failed: " + e.getMessage()
                        + " — doosra phone 'Wait' par hai?");
            }
        }).start();
    }

    /** Handshake, then the encrypted frame loop. Worker thread. */
    private void serve(BluetoothSocket socket) {
        try {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream output = new DataOutputStream(socket.getOutputStream());
            Crypto session = new Crypto();
            byte[] mine = session.publicKey();
            output.writeInt(mine.length);
            output.write(mine);
            output.flush();
            byte[] peer = new byte[in.readInt()];
            in.readFully(peer);
            String safety = session.handshake(peer);
            crypto = session;
            out = output;
            setStatus("Connected + encrypted: " + peerName
                    + "\nSafety number (bol kar milao): " + safety);
            if (pendingCall) {
                pendingCall = false;
                startOutgoingCall();
            }
            while (true) {
                byte[] frame = new byte[in.readInt()];
                in.readFully(frame);
                handle(session.decrypt(frame));
            }
        } catch (Exception e) {
            endCall(false);
            out = null;
            crypto = null;
            setStatus("Disconnected: " + e.getMessage());
        }
    }

    // --- Call signaling + audio ---

    private void startOutgoingCall() {
        calling = true;
        showCallPanel("Calling " + peerName + "…", false);
        new Thread(() -> sendFrame(5, new byte[0])).start();
    }

    private void answerCall(boolean accept) {
        if (accept && !ensureMic()) return;
        new Thread(() -> sendFrame(accept ? 6 : 7, new byte[0])).start();
        if (accept) beginCallAudio();
        else hideCallPanel();
    }

    private void beginCallAudio() {
        inCall = true;
        calling = false;
        callStartedAt = System.currentTimeMillis();
        callAudio = new CallAudio(adpcm -> sendFrame(9, adpcm));
        callAudio.start();
        showCallPanel("Call: " + peerName + "  00:00", true);
        timer.postDelayed(this::tickTimer, 1000);
    }

    private void tickTimer() {
        if (!inCall) return;
        long secs = (System.currentTimeMillis() - callStartedAt) / 1000;
        runOnUiThread(() -> callLabel.setText(String.format(
                "Call: %s  %02d:%02d", peerName, secs / 60, secs % 60)));
        timer.postDelayed(this::tickTimer, 1000);
    }

    private void endCall(boolean notify) {
        if (notify && (inCall || calling)) {
            new Thread(() -> sendFrame(8, new byte[0])).start();
        }
        inCall = false;
        calling = false;
        if (callAudio != null) { callAudio.stop(); callAudio = null; }
        hideCallPanel();
    }

    private void showCallPanel(String label, boolean inCallUi) {
        runOnUiThread(() -> {
            callLabel.setText(label);
            callPanel.setVisibility(View.VISIBLE);
            // Accept/Reject only for incoming; Mute/End only in call.
            LinearLayout buttons = (LinearLayout) callPanel.getChildAt(1);
            buttons.getChildAt(0).setVisibility(inCallUi ? View.GONE : View.VISIBLE);
            buttons.getChildAt(1).setVisibility(inCallUi ? View.GONE : View.VISIBLE);
            buttons.getChildAt(2).setVisibility(inCallUi ? View.VISIBLE : View.GONE);
            buttons.getChildAt(3).setVisibility(View.VISIBLE);
            muteButton.setText("Mute");
        });
    }

    private void hideCallPanel() {
        runOnUiThread(() -> callPanel.setVisibility(View.GONE));
    }

    // --- Frames ---

    private void handle(byte[] payload) throws Exception {
        int type = payload[0];
        if (type == 1) {
            addMessage(peerName + ": " + new String(payload, 1, payload.length - 1,
                    StandardCharsets.UTF_8));
        } else if (type == 2) {
            String meta = new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8);
            int split = meta.lastIndexOf('\n');
            String name = new File(meta.substring(0, split)).getName();
            incomingLeft = Long.parseLong(meta.substring(split + 1));
            incomingFile = new File(getExternalFilesDir(null), name);
            incomingStream = new FileOutputStream(incomingFile);
            addMessage("File aa rahi hai: " + name + " (" + incomingLeft + " bytes)");
        } else if (type == 3 && incomingStream != null) {
            incomingStream.write(payload, 1, payload.length - 1);
            incomingLeft -= payload.length - 1;
            if (incomingLeft <= 0) finishIncoming();
        } else if (type == 4 && incomingStream != null) {
            finishIncoming();
        } else if (type == 5) { // incoming call
            showCallPanel(peerName + " call kar raha/rahi hai…", false);
        } else if (type == 6) { // accepted
            beginCallAudio();
        } else if (type == 7) { // rejected
            calling = false;
            hideCallPanel();
            toast("Call reject ho gayi");
        } else if (type == 8) { // ended
            endCall(false);
            addMessage("Call khatam");
        } else if (type == 9 && callAudio != null) { // audio
            byte[] adpcm = new byte[payload.length - 1];
            System.arraycopy(payload, 1, adpcm, 0, adpcm.length);
            callAudio.offer(adpcm);
        }
    }

    private void finishIncoming() throws Exception {
        incomingStream.close();
        incomingStream = null;
        addMessage("File saved: " + incomingFile.getAbsolutePath());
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
                sendFrame(2, (name + "\n" + size).getBytes(StandardCharsets.UTF_8));
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        byte[] chunk = new byte[n];
                        System.arraycopy(buf, 0, chunk, 0, n);
                        sendFrame(3, chunk);
                    }
                }
                sendFrame(4, new byte[0]);
                addMessage("File bheji: " + name);
            } catch (Exception e) {
                setStatus("File send failed: " + e.getMessage());
            }
        }).start();
    }

    private void setStatus(String text) {
        runOnUiThread(() -> status.setText(text));
    }

    private void addMessage(String text) {
        runOnUiThread(() -> messages.add(text));
    }

    private void toast(String text) {
        runOnUiThread(() -> Toast.makeText(this, text, Toast.LENGTH_SHORT).show());
    }
}
