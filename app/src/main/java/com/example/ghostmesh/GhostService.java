package com.example.ghostmesh;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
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
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Vibrator;
import android.util.Log;

import androidx.core.app.NotificationCompat;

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

public class GhostService extends Service {

    // --- SABİTLER ---
    private static final String CHANNEL_ID = "GhostMeshChannel";
    private static final int NOTIFICATION_ID = 1;
    private static final long RELAY_DELAY_MIN = 1000;
    private static final long RELAY_DELAY_MAX = 3000;
    private static final int CHUNK_SIZE_LIMIT = 12; // BLE Payload limiti (31 byte) yüzünden düşürüldü
    private static final int INITIAL_TTL = 3;

    // Intent Aksiyonları
    public static final String ACTION_LOG = "com.example.ghostmesh.LOG_EVENT";
    public static final String ACTION_BROADCAST_MESSAGE = "ACTION_BROADCAST_MESSAGE";
    public static final String EXTRA_MESSAGE = "message";
    public static final String EXTRA_PIN = "pin";
    public static final String EXTRA_LOG_MESSAGE = "log_message";
    public static final String EXTRA_LOG_TYPE = "log_type";

    // Değişkenler
    private String myUsername = "Unknown";
    private String currentPin = ""; 
    private final Random random = new Random();
    private final Set<String> seenPacketIDs = new HashSet<>();
    private final Map<String, List<String>> incomingMessageBuffer = new HashMap<>();
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm", Locale.getDefault());

    // Donanım
    private BluetoothAdapter bluetoothAdapter;
    private BluetoothLeAdvertiser advertiser;
    private BluetoothLeScanner scanner;
    private boolean isScanning = false;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        startForeground(NOTIFICATION_ID, createNotification());
        
        initializeBluetooth();
        logToActivity("Hayalet Ağ Çekirdeği Başlatıldı.", "SYSTEM");
        startScanning();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            // Kullanıcı adı güncellemesi
            if (intent.hasExtra("USERNAME")) {
                myUsername = intent.getStringExtra("USERNAME");
            }
            if (intent.hasExtra("UPDATE_USERNAME")) {
                myUsername = intent.getStringExtra("UPDATE_USERNAME");
            }

            // Mesaj Gönderme İsteği
            if (ACTION_BROADCAST_MESSAGE.equals(intent.getAction())) {
                String msg = intent.getStringExtra(EXTRA_MESSAGE);
                String pin = intent.getStringExtra(EXTRA_PIN);
                if (msg != null && pin != null) {
                    currentPin = pin; // PIN'i hafızaya al
                    sendChunkedMessage(msg, pin, INITIAL_TTL);
                }
            }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopScanning();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // --- BLUETOOTH KURULUMU ---
    private void initializeBluetooth() {
        BluetoothManager manager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        if (manager != null) {
            bluetoothAdapter = manager.getAdapter();
            if (bluetoothAdapter != null && bluetoothAdapter.isEnabled()) {
                advertiser = bluetoothAdapter.getBluetoothLeAdvertiser();
                scanner = bluetoothAdapter.getBluetoothLeScanner();
            }
        }
    }

    // --- TARAMA (SCANNING) ---
    @SuppressLint("MissingPermission")
    private void startScanning() {
        if (scanner != null && !isScanning) {
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build();
            scanner.startScan(null, settings, scanCallback);
            isScanning = true;
            Log.d("GhostService", "Tarama başlatıldı.");
        }
    }

    @SuppressLint("MissingPermission")
    private void stopScanning() {
        if (scanner != null && isScanning) {
            scanner.stopScan(scanCallback);
            isScanning = false;
        }
    }

    // --- TARAMA SONUCU VE MANTIK ---
    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            if (result.getScanRecord() == null) return;
            
            // Veriyi al (Manufacturer ID 0xFFFF)
            byte[] encryptedData = result.getScanRecord().getManufacturerSpecificData(0xFFFF);

            if (encryptedData != null && !currentPin.isEmpty()) {
                
                // Şifreyi Çöz (GhostSecurity.java ile uyumlu)
                String decryptedRaw = GhostSecurity.decrypt(encryptedData, currentPin);

                if (decryptedRaw != null) {
                    // Paket Formatı: ID|USER|MSG|TTL|TOTAL|INDEX
                    String[] parts = decryptedRaw.split("\\|");
                    if (parts.length < 6) return;

                    try {
                        String pId = parts[0];
                        String pUser = parts[1];
                        String pChunkData = parts[2];
                        int pTtl = Integer.parseInt(parts[3]);
                        int pTotal = Integer.parseInt(parts[4]);
                        int pIndex = Integer.parseInt(parts[5]);

                        // 1. Daha önce gördük mü? (Deduplication)
                        String packetKey = pId + "_" + pIndex;
                        if (seenPacketIDs.contains(packetKey)) return;
                        seenPacketIDs.add(packetKey);
                        if (seenPacketIDs.size() > 500) seenPacketIDs.clear(); 

                        // 2. Mesajı Birleştirme Mantığı
                        collectAndDisplayChunk(pId, pUser, pChunkData, pTotal, pIndex, result.getRssi());

                        // 3. Röle (Relay) Mantığı
                        if (pTtl > 0 && !pUser.equals(myUsername)) {
                            relayPacket(decryptedRaw, currentPin, pTtl - 1);
                        }

                    } catch (Exception e) {
                        Log.e("GhostService", "Paket işleme hatası", e);
                    }
                }
            }
        }
    };

    // --- MESAJ GÖNDERİMİ (PARÇALAMA) ---
    private void sendChunkedMessage(String fullMsg, String pin, int ttl) {
        // Mesajı parçalara böl
        int totalChunks = (int) Math.ceil((double) fullMsg.length() / CHUNK_SIZE_LIMIT);
        String messageID = String.valueOf(random.nextInt(999999));

        if (totalChunks > 10) {
            logToActivity("UYARI: Mesaj çok uzun, gönderilemedi.", "SYSTEM");
            return;
        }

        logToActivity("Mesaj şifreleniyor ve gönderiliyor (" + totalChunks + " parça)...", "SYSTEM");

        for (int i = 0; i < totalChunks; i++) {
            int start = i * CHUNK_SIZE_LIMIT;
            int end = Math.min(start + CHUNK_SIZE_LIMIT, fullMsg.length());
            String chunkData = fullMsg.substring(start, end);

            // RAW FORMAT: ID|USER|MSG|TTL|TOTAL|INDEX
            String fullPacket = messageID + "|" + myUsername + "|" + chunkData + "|" + ttl + "|" + totalChunks + "|" + i;

            // Kendimiz de bu paketi "gördük" olarak işaretleyelim
            seenPacketIDs.add(messageID + "_" + i);

            // Gecikmeli gönderim (Flood yapmamak için)
            final String packetToSend = fullPacket;
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                sendBlePacket(packetToSend, pin);
            }, i * 150); 
        }
    }

    // --- RÖLE MANTIĞI ---
    private void relayPacket(String rawPacket, String pin, int newTtl) {
        String[] parts = rawPacket.split("\\|");
        if (parts.length < 6) return;

        // TTL değerini güncelle: ID|USER|MSG|NEW_TTL|TOTAL|INDEX
        String updatedPacket = parts[0] + "|" + parts[1] + "|" + parts[2] + "|" + newTtl + "|" + parts[4] + "|" + parts[5];

        long delay = RELAY_DELAY_MIN + random.nextInt((int) (RELAY_DELAY_MAX - RELAY_DELAY_MIN));
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            sendBlePacket(updatedPacket, pin);
        }, delay);
    }

    // --- BLE YAYINI YAPMA (ADVERTISING) ---
    @SuppressLint("MissingPermission")
    private void sendBlePacket(String rawData, String pin) {
        if (advertiser == null) return;

        // Şifrele (GhostSecurity.encrypt artık List<byte[]> dönüyor, ilk elemanı al)
        List<byte[]> encryptedList = GhostSecurity.encrypt(rawData, pin);
        
        if (encryptedList == null || encryptedList.isEmpty()) {
            Log.e("GhostService", "Şifreleme başarısız. Veri çok uzun olabilir.");
            return;
        }
        
        // Tek parça gönderim (Parçalama üst seviyede yapıldı)
        byte[] encryptedData = encryptedList.get(0); 

        AdvertiseSettings settings = new AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(false)
                .build();

        AdvertiseData data = new AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .addManufacturerData(0xFFFF, encryptedData)
                .build();

        advertiser.startAdvertising(settings, data, advertiseCallback);

        // 1 saniye sonra yayını durdur
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (advertiser != null) advertiser.stopAdvertising(advertiseCallback);
        }, 1000);
    }

    private final AdvertiseCallback advertiseCallback = new AdvertiseCallback() {
        @Override
        public void onStartFailure(int errorCode) {
            super.onStartFailure(errorCode);
            Log.e("GhostService", "Yayın hatası: " + errorCode);
        }
    };

    // --- PARÇA BİRLEŞTİRME ---
    private void collectAndDisplayChunk(String pId, String pUser, String pChunkData, int totalChunks, int chunkIndex, int rssi) {
        incomingMessageBuffer.computeIfAbsent(pId, k -> new ArrayList<>(totalChunks));
        List<String> chunkList = incomingMessageBuffer.get(pId);

        // Listeyi null ile doldur
        while (chunkList.size() < totalChunks) {
            chunkList.add(null);
        }
        
        chunkList.set(chunkIndex, pChunkData);

        // Kontrol et: Hepsi geldi mi?
        boolean complete = true;
        for (String c : chunkList) {
            if (c == null) {
                complete = false;
                break;
            }
        }

        if (complete) {
            String fullMessage = String.join("", chunkList);
            String time = timeFormat.format(new Date());
            String rssiIcon = rssi > -65 ? "🟢" : (rssi > -85 ? "🟡" : "🔴");
            
            String htmlLog = "<font color='#FF9800'><b>[" + time + "] " + pUser + ":</b> " + fullMessage + 
                             "</font> <font size='2'>" + rssiIcon + "</font>";
            
            logToActivity(htmlLog, "HTML");
            incomingMessageBuffer.remove(pId);
        }
    }

    // --- UI GÜNCELLEME ---
    private void logToActivity(String msg, String type) {
        Intent intent = new Intent(ACTION_LOG);
        intent.putExtra(EXTRA_LOG_MESSAGE, msg);
        intent.putExtra(EXTRA_LOG_TYPE, type);
        sendBroadcast(intent);
    }

    // --- FOREGROUND SERVICE NOTIFICATION ---
    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel serviceChannel = new NotificationChannel(
                    CHANNEL_ID,
                    "Ghost Mesh Hizmet Kanalı",
                    NotificationManager.IMPORTANCE_DEFAULT
            );
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(serviceChannel);
        }
    }
    
    private Notification createNotification() {
        // NotificationCompat.Builder için context 'this' (Service) olarak verilir.
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Ghost Mesh Aktif")
                .setContentText("Ağ dinleniyor...")
                .setSmallIcon(android.R.drawable.ic_menu_rotate)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
    }
}