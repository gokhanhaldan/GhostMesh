package com.example.ghostmesh;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Vibrator;
import android.text.Html;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

public class MainActivity extends AppCompatActivity {

    // --- SİSTEM AYARLARI ---
    private static final long RELAY_DELAY_MIN = 1000;
    private static final long RELAY_DELAY_MAX = 3000;
    private static final int MAX_PACKET_SIZE = 48; // AES padding ile güvenli sınır
    private static final int CHUNK_SIZE_LIMIT = 15; // Parçalama sınırı
    private static final int INITIAL_TTL = 3; 

    // Veri Yapıları
    private String myUsername;
    private Set<String> seenPacketIDs = new HashSet<>(); 
    private Map<String, List<String>> incomingMessageBuffer = new HashMap<>(); 
    private Random random = new Random();
    private SharedPreferences prefs;
    private SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm", Locale.getDefault());

    // Donanım
    private ToneGenerator toneGen;
    private Vibrator vibrator;
    private BluetoothAdapter bluetoothAdapter;
    private BluetoothLeAdvertiser advertiser;
    private BluetoothLeScanner scanner;

    // Arayüz
    private TextView logView;
    private EditText messageInput;
    private EditText pinInput;
    private Button btnBroadcast;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // Ekranı açık tut (Basit arka plan çözümü)
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // Donanım Başlatma
        prefs = getSharedPreferences("GhostConfigs", MODE_PRIVATE);
        toneGen = new ToneGenerator(AudioManager.STREAM_MUSIC, 100);
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);

        // Arayüz Bağlama
        logView = findViewById(R.id.logView);
        messageInput = findViewById(R.id.messageInput);
        pinInput = findViewById(R.id.pinInput);
        btnBroadcast = findViewById(R.id.btnBroadcast);

        loadUsername();
        restoreLogs();
        
        // İzinleri Kontrol Et ve Başlat
        checkPermissions();

        // --- BUTON AKSİYONU ---
        btnBroadcast.setOnClickListener(v -> {
            String msg = messageInput.getText().toString().trim();
            String pin = pinInput.getText().toString().trim();

            if (msg.isEmpty()) return;
            if (pin.isEmpty()) {
                logSystem("HATA: Kanal PIN kodu girilmedi.");
                return;
            }

            // KOMUT KONTROLÜ
            if (msg.startsWith("/")) {
                processCommand(msg);
                messageInput.setText("");
                return;
            }

            // MESAJ GÖNDERİMİ
            sendChunkedMessage(msg, pin, INITIAL_TTL);
            messageInput.setText("");
        });
    }

    // --- 1. KOMUT İŞLEMCİSİ ---
    private void processCommand(String cmd) {
        if (cmd.startsWith("/nick ")) {
            String newName = cmd.substring(6).trim();
            if (!newName.isEmpty() && newName.length() <= 10) {
                myUsername = newName;
                prefs.edit().putString("username", myUsername).apply();
                logSystem("Kod adı değiştirildi: " + myUsername);
            } else {
                logSystem("HATA: İsim çok uzun (Max 10) veya boş.");
            }
        } else if (cmd.equals("/clear")) {
            logView.setText("");
            prefs.edit().putString("logs", "").apply();
            logSystem("Terminal temizlendi.");
        } else if (cmd.equals("/help")) {
            logSystem("--- KOMUT LİSTESİ ---<br>/nick [isim]<br>/clear<br>/help");
        } else {
            logSystem("Bilinmeyen komut.");
        }
    }

    // --- 2. GÖNDERİM MOTORU (PARÇALAMA & AES) ---
    private void sendChunkedMessage(String fullMsg, String pin, int ttl) {
        int totalChunks = (int) Math.ceil((double) fullMsg.length() / CHUNK_SIZE_LIMIT);
        String messageID = String.valueOf(random.nextInt(999999));

        if (totalChunks > 5) { 
            logSystem("UYARI: Mesaj çok uzun (Max 5 parça).");
            return;
        }

        logSystem("Gönderiliyor: " + totalChunks + " parça...");

        for (int i = 0; i < totalChunks; i++) {
            int start = i * CHUNK_SIZE_LIMIT;
            int end = Math.min(start + CHUNK_SIZE_LIMIT, fullMsg.length());
            String chunkData = fullMsg.substring(start, end);

            // PROTOKOL: ID|USER|MSG_FRAGMENT|TTL|TOTAL_CHUNKS|CHUNK_INDEX
            String fullPacket = messageID + "|" + myUsername + "|" + chunkData + "|" + ttl + "|" + totalChunks + "|" + i;

            String chunkKey = messageID + "_" + i;
            seenPacketIDs.add(chunkKey); 
            
            // Sıralı gönderim
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                 sendBlePacket(fullPacket, pin);
            }, i * 100); 
        }
        
        // Ekrana Yaz
        String time = timeFormat.format(new Date());
        logHtml("<font color='#00FF41'><b>[" + time + "] " + myUsername + ":</b> " + fullMsg + "</font>");
    }

    // --- 3. RÖLE MOTORU ---
    private void relayPacket(String rawPacket, String pin, int newTtl) {
        if (newTtl <= 0) return; 
        
        // TTL güncelle ve yeniden paketle
        String updatedPacket = updateRawPacketTTL(rawPacket, newTtl);
        if (updatedPacket == null) return;
        
        // Rastgele gecikme ile ilet
        long delay = RELAY_DELAY_MIN + random.nextInt((int)(RELAY_DELAY_MAX - RELAY_DELAY_MIN));
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            sendBlePacket(updatedPacket, pin);
        }, delay);
    }
    
    private String updateRawPacketTTL(String rawPacket, int newTtl) {
        String[] parts = rawPacket.split("\\|");
        if (parts.length < 6) return null; 
        // TTL değeri 4. index (3)
        return parts[0] + "|" + parts[1] + "|" + parts[2] + "|" + newTtl + "|" + parts[4] + "|" + parts[5];
    }

    private void sendBlePacket(String rawData, String pin) {
        if (advertiser == null) return;

        // AES Şifreleme (GhostSecurity.java'yı kullanır)
        // Not: GhostSecurity.encrypt metodunun List<byte[]> değil, byte[] döndürdüğünü varsayıyoruz.
        // Eğer List dönüyorsa .get(0) kullanıyoruz.
        List<byte[]> encryptedList = GhostSecurity.encrypt(rawData, pin); 
        if (encryptedList == null || encryptedList.isEmpty()) return;
        
        byte[] encryptedMsg = encryptedList.get(0);

        if (encryptedMsg.length > MAX_PACKET_SIZE) {
            logSystem("HATA: Paket boyutu sınırı aştı (" + encryptedMsg.length + ")");
            return;
        }

        AdvertiseSettings settings = new AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(false)
                .build();

        AdvertiseData data = new AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .addManufacturerData(0xFFFF, encryptedMsg)
                .build();

        advertiser.startAdvertising(settings, data, advertiseCallback);

        // 3 saniye yayınla ve dur
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (advertiser != null) advertiser.stopAdvertising(advertiseCallback);
        }, 3000);
    }

    private AdvertiseCallback advertiseCallback = new AdvertiseCallback() {
        @Override
        public void onStartFailure(int errorCode) {
            // Hata sessizce geçiştirilebilir veya loglanabilir
        }
    };

    // --- 4. DİNLEME VE TOPLAMA MOTORU ---
    private void startScanning() {
        if (scanner == null) return;
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build();
        scanner.startScan(null, settings, scanCallback);
        logSystem("Sistem Aktif. Dinleniyor...");
    }

    private ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            if (result.getScanRecord() == null) return;
            byte[] encryptedData = result.getScanRecord().getManufacturerSpecificData(0xFFFF);

            if (encryptedData != null) {
                String currentPin = pinInput.getText().toString();
                if (currentPin.isEmpty()) return;

                String decryptedRaw = GhostSecurity.decrypt(encryptedData, currentPin);

                if (decryptedRaw != null) {
                    // ID|USER|MSG|TTL|TOTAL|INDEX
                    String[] parts = decryptedRaw.split("\\|");
                    
                    if (parts.length < 6) return; 
                    
                    String pId = parts[0];
                    String pUser = parts[1];
                    String pChunkData = parts[2];
                    int currentTTL = 0;
                    int totalChunks = 0;
                    int chunkIndex = 0;

                    try {
                        currentTTL = Integer.parseInt(parts[3]);
                        totalChunks = Integer.parseInt(parts[4]);
                        chunkIndex = Integer.parseInt(parts[5]);
                    } catch (NumberFormatException e) { return; }

                    // DEDUPLICATION
                    String chunkKey = pId + "_" + chunkIndex; 
                    if (seenPacketIDs.contains(chunkKey)) return; 
                    seenPacketIDs.add(chunkKey);
                    if (seenPacketIDs.size() > 500) seenPacketIDs.clear(); 
                    
                    // PARÇA TOPLA
                    collectAndDisplayChunk(pId, pUser, pChunkData, totalChunks, chunkIndex, result.getRssi());

                    // RÖLE
                    if (currentTTL > 0 && !pUser.equals(myUsername)) {
                        int nextTTL = currentTTL - 1;
                        relayPacket(decryptedRaw, currentPin, nextTTL);
                    }
                }
            }
        }
    };
    
    private void collectAndDisplayChunk(String pId, String pUser, String pChunkData, int totalChunks, int chunkIndex, int rssi) {
        incomingMessageBuffer.computeIfAbsent(pId, k -> new ArrayList<>(totalChunks));
        List<String> chunkList = incomingMessageBuffer.get(pId);

        while (chunkList.size() < totalChunks) chunkList.add(null);
        chunkList.set(chunkIndex, pChunkData);

        boolean allReceived = true;
        for (String c : chunkList) if (c == null) allReceived = false;

        if (allReceived) {
            String fullMessage = String.join("", chunkList);
            String time = timeFormat.format(new Date());
            String distIcon = getDistanceIcon(rssi);
            
            logHtml("<font color='#FF9800'><b>[" + time + "] " + pUser + ":</b> " + fullMessage + 
                    "</font> <font size='2'>" + distIcon + " ✅</font>");

            notifyUser();
            incomingMessageBuffer.remove(pId);
        }
    }

    // --- YARDIMCI FONKSİYONLAR ---
    private void logHtml(String html) {
        runOnUiThread(() -> {
            logView.append(Html.fromHtml("<br>" + html, Html.FROM_HTML_MODE_LEGACY));
            scrollDown();
            saveLog(html);
        });
    }

    private void logSystem(String msg) {
        String html = "<font color='#888888'><i>> " + msg + "</i></font>";
        logHtml(html);
    }

    private void scrollDown() {
        logView.post(() -> {
            View parent = (View) logView.getParent();
            parent.scrollBy(0, 1000);
        });
    }

    private void notifyUser() {
        try {
            if (toneGen != null) toneGen.startTone(ToneGenerator.TONE_PROP_BEEP, 150);
            if (vibrator != null && vibrator.hasVibrator()) vibrator.vibrate(100);
        } catch (Exception e) {}
    }

    private String getDistanceIcon(int rssi) {
        if (rssi > -60) return "🟢";
        if (rssi > -85) return "🟡";
        return "🔴";
    }

    private void loadUsername() {
        myUsername = prefs.getString("username", "");
        if (myUsername.isEmpty()) {
            myUsername = "Agent-" + (100 + random.nextInt(900));
            prefs.edit().putString("username", myUsername).apply();
        }
    }

    private void restoreLogs() {
        String logs = prefs.getString("logs", "");
        if (!logs.isEmpty()) {
            logView.setText(Html.fromHtml(logs, Html.FROM_HTML_MODE_LEGACY));
            scrollDown();
        }
    }

    private void saveLog(String newEntry) {
        String current = prefs.getString("logs", "") + "<br>" + newEntry;
        if (current.length() > 10000) current = current.substring(current.length() - 10000); 
        prefs.edit().putString("logs", current).apply();
    }

    // --- BLUETOOTH BAŞLATMA ---
    private void initBluetooth() {
        BluetoothManager manager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        bluetoothAdapter = manager.getAdapter();
        if (bluetoothAdapter != null && bluetoothAdapter.isEnabled()) {
            if (bluetoothAdapter.isMultipleAdvertisementSupported()) {
                advertiser = bluetoothAdapter.getBluetoothLeAdvertiser();
                scanner = bluetoothAdapter.getBluetoothLeScanner();
                startScanning();
                logSystem("Sistem Hazır. Kimlik: " + myUsername);
            } else {
                logSystem("HATA: Cihaz yayın yapmayı desteklemiyor.");
            }
        } else {
            logSystem("Bluetooth Kapalı! Lütfen açın.");
        }
    }

    private void checkPermissions() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT
            }, 1);
        } else { initBluetooth(); }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) initBluetooth();
        else Toast.makeText(this, "İzinler gerekli!", Toast.LENGTH_SHORT).show();
    }
}