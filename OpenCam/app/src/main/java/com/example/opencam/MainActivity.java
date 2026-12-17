package com.example.opencam;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.hardware.Camera;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Bundle;
import android.os.Environment;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private FrameLayout cameraPreviewLayout;
    private Button cameraToggleButton;
    private TextView webMessageLabel;
    private TextView robotStatus;
    private Button connectButton;
    private Button disconnectButton;
    private LinearLayout discoveredDevices;
    private android.hardware.Camera mCamera;
    private CameraPreview mCameraPreview;
    private boolean isCapturing;
    private boolean cameraEnabled;
    private long lastCameraFrameAt;
    private static final String COMMAND_FORWARD = "w";
    private static final String COMMAND_BACKWARD = "s";
    private static final String COMMAND_TURN_LEFT = "a";
    private static final String COMMAND_TURN_RIGHT = "d";
    private static final String COMMAND_LATERAL_LEFT = "q";
    private static final String COMMAND_LATERAL_RIGHT = "e";
    private static final String COMMAND_STOP = "0";
    private static final String COMMAND_SPEED_ONE = "1";
    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private BluetoothAdapter bluetoothAdapter = BluetoothAdapter.getDefaultAdapter();
    private BluetoothSocket bluetoothSocket;
    private InputStream bluetoothInputStream;
    private OutputStream robotBluetoothOutputStream;
    private final ExecutorService connectionExecutor = Executors.newSingleThreadExecutor();
    private final ArrayList<BluetoothDevice> deviceList = new ArrayList<>();
    private boolean receiverRegistered;
    private ActivityResultLauncher<Intent> enableBluetoothLauncher;
    private ActivityResultLauncher<String[]> bluetoothPermissionsLauncher;
    private ActivityResultLauncher<String> locationPermissionLauncher;
    private final ActivityResultLauncher<String> cameraPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) {
                    startCameraPreview();
                } else {
                    updateCameraInterface(false);
                    Toast.makeText(this, "Se necesita permiso para usar la cámara", Toast.LENGTH_LONG).show();
                }
            });
    private final Camera.PreviewCallback cameraPreviewCallback = (data, camera) -> {
        long now = System.currentTimeMillis();
        if (data == null || now - lastCameraFrameAt < 700) {
            return;
        }
        lastCameraFrameAt = now;

        try {
            Camera.Parameters parameters = camera.getParameters();
            Camera.Size previewSize = parameters.getPreviewSize();
            if (previewSize == null) {
                return;
            }
            YuvImage image = new YuvImage(data, parameters.getPreviewFormat(),
                    previewSize.width, previewSize.height, null);
            ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
            boolean compressed = image.compressToJpeg(
                    new Rect(0, 0, previewSize.width, previewSize.height), 65, jpeg);
            if (compressed) {
                NetworkExecutor.updateCameraFrame(jpeg.toByteArray());
            }
        } catch (RuntimeException e) {
            Log.e("CameraFeed", "No se pudo convertir el fotograma de cámara", e);
        }
    };
    android.hardware.Camera.PictureCallback mPicture = new
            android.hardware.Camera.PictureCallback() {
                @Override
                public void onPictureTaken(byte[] data, android.hardware.Camera camera) {
                    try {
                        if (data == null) {
                            throw new IOException("La cámara devolvió una imagen vacía");
                        }
                        File pictureFile = getOutputMediaFile();
                        if (pictureFile == null) {
                            throw new IOException("No se pudo crear el archivo de la imagen");
                        }
                        try (FileOutputStream output = new FileOutputStream(pictureFile)) {
                            output.write(data);
                        }
                        runOnUiThread(() -> Toast.makeText(MainActivity.this,
                                "Foto guardada: " + pictureFile.getName(), Toast.LENGTH_SHORT).show());
                    } catch (IOException e) {
                        Log.e("onPictureTaken", "No se pudo guardar la foto", e);
                        runOnUiThread(() -> Toast.makeText(MainActivity.this,
                                "No se pudo guardar la foto", Toast.LENGTH_SHORT).show());
                    } finally {
                        isCapturing = false;
                        try {
                            camera.startPreview();
                        } catch (RuntimeException e) {
                            Log.e("onPictureTaken", "No se pudo reanudar la vista previa", e);
                        }
                    }
                }
            };
    private Handler handlerNetworkExecutorResult;
    private NetworkExecutor networkExecutor;
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);
        cameraPreviewLayout = findViewById(R.id.cameraView);
        cameraToggleButton = findViewById(R.id.cameraToggleButton);
        webMessageLabel = findViewById(R.id.webMessageLabel);
        robotStatus = findViewById(R.id.robotStatus);
        connectButton = findViewById(R.id.conButton);
        disconnectButton = findViewById(R.id.desButton);
        discoveredDevices = findViewById(R.id.discoveredDevices);
        updateCameraInterface(false);
        cameraToggleButton.setOnClickListener(v -> setCameraEnabled(!cameraEnabled));
        connectButton.setOnClickListener(this::onClickConnectButton);
        disconnectButton.setOnClickListener(v -> disconnectFromRobot());

        enableBluetoothLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    if (bluetoothAdapter != null && bluetoothAdapter.isEnabled()) {
                        startDiscovery();
                    } else {
                        showConnectionStatus("Bluetooth sigue desactivado", Color.rgb(183, 28, 28));
                    }
                });
        bluetoothPermissionsLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestMultiplePermissions(), results -> {
                    if (hasBluetoothPermissions()) {
                        prepareBluetoothConnection();
                    } else {
                        showConnectionStatus("Permisos Bluetooth denegados", Color.rgb(183, 28, 28));
                    }
                });
        locationPermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(), granted -> {
                    if (granted) {
                        prepareBluetoothConnection();
                    } else {
                        showConnectionStatus("Permiso de ubicación denegado", Color.rgb(183, 28, 28));
                    }
                });
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });
        handlerNetworkExecutorResult = new Handler(Looper.getMainLooper()) {
            @Override
            public void handleMessage(Message msg) {
                if (msg == null || !(msg.obj instanceof String)) {
                    Log.w("NetworkExecutor", "Mensaje nulo o con formato no válido");
                    return;
                }

                String command = (String) msg.obj;
                Log.d("handlerNetworkExecutorResult", command);
                if (command.startsWith("MESSAGE:")) {
                    String message = getMessageFromWeb(command);
                    webMessageLabel.setText(message);
                    sendMessageToRobot(message);
                    return;
                }
                switch (command) {
                    case COMMAND_FORWARD:
                        forward();
                        break;
                    case COMMAND_BACKWARD:
                        backward();
                        break;
                    case COMMAND_TURN_LEFT:
                        left();
                        break;
                    case COMMAND_TURN_RIGHT:
                        right();
                        break;
                    case COMMAND_LATERAL_LEFT:
                        lateralLeft();
                        break;
                    case COMMAND_LATERAL_RIGHT:
                        lateralRight();
                        break;
                    case COMMAND_STOP:
                        stopRobot();
                        break;
                    case "CAMERA_ON":
                        setCameraEnabled(true);
                        break;
                    case "CAMERA_OFF":
                        setCameraEnabled(false);
                        break;
                    case "CAMERA":
                        captureCamera();
                        break;
                    default:
                        Log.w("NetworkExecutor", "Comando desconocido: " + command);
                }
            }
        };

        networkExecutor = new NetworkExecutor(this, handlerNetworkExecutorResult);
        networkExecutor.start();
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            startCameraPreview();
        } else {
            cameraPermissionLauncher.launch(android.Manifest.permission.CAMERA);
        }
    }

    private void onClickConnectButton(View view) {
        prepareBluetoothConnection();
    }

    private void prepareBluetoothConnection() {
        if (bluetoothAdapter == null) {
            showConnectionStatus("Este dispositivo no tiene Bluetooth", Color.rgb(183, 28, 28));
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasBluetoothPermissions()) {
            bluetoothPermissionsLauncher.launch(new String[]{
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT
            });
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && !hasLocationPermission()) {
            locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION);
            return;
        }

        try {
            if (!bluetoothAdapter.isEnabled()) {
                showConnectionStatus("Solicitando activar Bluetooth…", Color.rgb(245, 124, 0));
                enableBluetoothLauncher.launch(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
                return;
            }
            startDiscovery();
        } catch (SecurityException e) {
            showConnectionStatus("Falta permiso para acceder a Bluetooth", Color.rgb(183, 28, 28));
        }
    }

    private boolean hasBluetoothPermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true;
        }
        return ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN)
                == PackageManager.PERMISSION_GRANTED
                && ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasLocationPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void startDiscovery() {
        if (bluetoothAdapter == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasBluetoothPermissions()) {
            prepareBluetoothConnection();
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && !hasLocationPermission()) {
            prepareBluetoothConnection();
            return;
        }

        deviceList.clear();
        discoveredDevices.removeAllViews();
        addDeviceMessage("Buscando dispositivos Bluetooth…");
        showConnectionStatus("Buscando robots cercanos…", Color.rgb(245, 124, 0));

        if (!receiverRegistered) {
            IntentFilter filter = new IntentFilter();
            filter.addAction(BluetoothDevice.ACTION_FOUND);
            filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED);
            filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
            ContextCompat.registerReceiver(
                    this, discoveryResult, filter, ContextCompat.RECEIVER_EXPORTED);
            receiverRegistered = true;
        }

        try {
            if (!bluetoothAdapter.isDiscovering() && !bluetoothAdapter.startDiscovery()) {
                showConnectionStatus("No se pudo iniciar la búsqueda Bluetooth", Color.rgb(183, 28, 28));
                addDeviceMessage("No se pudo iniciar la búsqueda.");
            }
        } catch (SecurityException e) {
            showConnectionStatus("Falta permiso para buscar dispositivos Bluetooth", Color.rgb(183, 28, 28));
        }
    }

    private void addDeviceMessage(String message) {
        TextView row = new TextView(this);
        row.setText(message);
        row.setTextColor(Color.WHITE);
        row.setTextSize(15);
        row.setPadding(12, 10, 12, 10);
        discoveredDevices.addView(row);
    }

    private void addDiscoveredDevice(BluetoothDevice device, String name) {
        Button row = new Button(this);
        row.setAllCaps(false);
        row.setText(name + "\n" + device.getAddress() + " - Toca para conectar");
        row.setOnClickListener(v -> connectToRobot(device, name, row));
        discoveredDevices.addView(row);
    }

    private void connectToRobot(BluetoothDevice device, String name, Button deviceRow) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasBluetoothPermissions()) {
            prepareBluetoothConnection();
            return;
        }
        deviceRow.setEnabled(false);
        deviceRow.setText("Conectando con " + name + "…");
        showConnectionStatus("Conectando con " + name + "…", Color.rgb(245, 124, 0));

        connectionExecutor.execute(() -> {
            BluetoothSocket newSocket = null;
            try {
                if (bluetoothAdapter != null && bluetoothAdapter.isDiscovering()) {
                    bluetoothAdapter.cancelDiscovery();
                }
                newSocket = device.createRfcommSocketToServiceRecord(SPP_UUID);
                newSocket.connect();
                InputStream newInputStream = newSocket.getInputStream();
                OutputStream newOutputStream = newSocket.getOutputStream();
                newOutputStream.write((COMMAND_SPEED_ONE + "\n").getBytes(StandardCharsets.UTF_8));
                newOutputStream.flush();
                BluetoothSocket connectedSocket = newSocket;

                runOnUiThread(() -> {
                    closeCurrentSocket();
                    bluetoothSocket = connectedSocket;
                    bluetoothInputStream = newInputStream;
                    robotBluetoothOutputStream = newOutputStream;
                    deviceRow.setEnabled(true);
                    deviceRow.setText("Conectado: " + name);
                    deviceRow.setBackgroundTintList(ColorStateList.valueOf(Color.rgb(46, 125, 50)));
                    showConnectionStatus("Conectado con " + name, Color.rgb(46, 125, 50));
                });
            } catch (Exception e) {
                Log.e("Bluetooth", "No se pudo conectar con " + name, e);
                if (newSocket != null) {
                    try {
                        newSocket.close();
                    } catch (IOException closeError) {
                        Log.w("Bluetooth", "No se pudo cerrar el socket fallido", closeError);
                    }
                }
                runOnUiThread(() -> {
                    deviceRow.setEnabled(true);
                    deviceRow.setText(name + " - Conexión fallida. Toca para reintentar.");
                    showConnectionStatus("No se pudo conectar con " + name, Color.rgb(183, 28, 28));
                });
            }
        });
    }

    private void disconnectFromRobot() {
        BluetoothSocket socket = bluetoothSocket;
        if (socket == null) {
            showConnectionStatus("No hay un robot conectado", Color.rgb(117, 117, 117));
            return;
        }
        showConnectionStatus("Desconectando…", Color.rgb(245, 124, 0));
        connectionExecutor.execute(() -> {
            try {
                socket.close();
            } catch (IOException | SecurityException e) {
                Log.w("Bluetooth", "Error al cerrar la conexión", e);
            } finally {
                runOnUiThread(() -> {
                    if (bluetoothSocket == socket) {
                        bluetoothSocket = null;
                        bluetoothInputStream = null;
                        robotBluetoothOutputStream = null;
                    }
                    showConnectionStatus("Desconectado", Color.rgb(117, 117, 117));
                });
            }
        });
    }

    private void showConnectionStatus(String message, int color) {
        robotStatus.setText(message);
        robotStatus.setTextColor(color);
    }

    private void closeCurrentSocket() {
        BluetoothSocket oldSocket = bluetoothSocket;
        bluetoothSocket = null;
        bluetoothInputStream = null;
        robotBluetoothOutputStream = null;
        if (oldSocket != null) {
            try {
                oldSocket.close();
            } catch (IOException | SecurityException e) {
                Log.w("Bluetooth", "No se pudo cerrar la conexión anterior", e);
            }
        }
    }

    private final BroadcastReceiver discoveryResult = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (BluetoothAdapter.ACTION_DISCOVERY_STARTED.equals(action)) {
                showConnectionStatus("Buscando robots cercanos…", Color.rgb(245, 124, 0));
            } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(action)) {
                if (deviceList.isEmpty()) {
                    addDeviceMessage("No se encontraron dispositivos.");
                    showConnectionStatus("Búsqueda terminada: no se encontraron dispositivos", Color.rgb(117, 117, 117));
                } else {
                    showConnectionStatus("Selecciona un dispositivo para conectar", Color.rgb(46, 125, 50));
                }
            } else if (BluetoothDevice.ACTION_FOUND.equals(action)) {
                BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (device == null) {
                    return;
                }
                try {
                    String address = device.getAddress();
                    for (BluetoothDevice listed : deviceList) {
                        if (address.equals(listed.getAddress())) {
                            return;
                        }
                    }
                    deviceList.add(device);
                    String name = intent.getStringExtra(BluetoothDevice.EXTRA_NAME);
                    if (name == null || name.trim().isEmpty()) {
                        name = device.getName();
                    }
                    addDiscoveredDevice(device,
                            name == null || name.trim().isEmpty() ? "Dispositivo sin nombre" : name);
                } catch (SecurityException e) {
                    Log.w("Bluetooth", "No se pudo leer la información del dispositivo", e);
                }
            }
        }
    };

    private void forward() {
        executeWebMovement(COMMAND_FORWARD, "Avanzar");
    }

    private void backward() {
        executeWebMovement(COMMAND_BACKWARD, "Retroceder");
    }

    private void left() {
        executeWebMovement(COMMAND_TURN_LEFT, "Girar a la izquierda");
    }

    private void right() {
        executeWebMovement(COMMAND_TURN_RIGHT, "Girar a la derecha");
    }

    private void lateralLeft() {
        executeWebMovement(COMMAND_LATERAL_LEFT, "Desplazarse lateralmente a la izquierda");
    }

    private void lateralRight() {
        executeWebMovement(COMMAND_LATERAL_RIGHT, "Desplazarse lateralmente a la derecha");
    }

    private void stopRobot() {
        executeWebMovement(COMMAND_STOP, "Detener");
    }

    private void executeWebMovement(String command, String description) {
        BluetoothSocket socket = bluetoothSocket;
        OutputStream outputStream = robotBluetoothOutputStream;
        if (socket == null || outputStream == null) {
            showConnectionStatus("Conecta el robot por Bluetooth para ejecutar el movimiento", Color.rgb(183, 28, 28));
            return;
        }

        connectionExecutor.execute(() -> {
            try {
                if (COMMAND_STOP.equals(command)) {
                    writeBluetoothLine(outputStream, COMMAND_STOP);
                    runOnUiThread(() -> showConnectionStatus(description, Color.rgb(46, 125, 50)));
                } else {
                    writeBluetoothLine(outputStream, COMMAND_SPEED_ONE);
                    writeBluetoothLine(outputStream, command);
                    runOnUiThread(() -> showConnectionStatus(
                            description + " (velocidad 1)", Color.rgb(46, 125, 50)));
                }
            } catch (IOException | SecurityException e) {
                Log.e("Bluetooth", "No se pudo enviar el movimiento", e);
                runOnUiThread(() -> showConnectionStatus(
                        "No se pudo enviar el movimiento al robot", Color.rgb(183, 28, 28)));
            }
        });
    }

    private void writeBluetoothLine(OutputStream outputStream, String command) throws IOException {
        outputStream.write((command + "\n").getBytes(StandardCharsets.UTF_8));
        outputStream.flush();
    }

    private String getMessageFromWeb(String handlerCommand) {
        if (handlerCommand == null || !handlerCommand.startsWith("MESSAGE:")) {
            return "";
        }
        return handlerCommand.substring("MESSAGE:".length()).trim();
    }

    private void sendMessageToRobot(String message) {
        if (message.isEmpty()) {
            return;
        }

        BluetoothSocket socket = bluetoothSocket;
        OutputStream outputStream = robotBluetoothOutputStream;
        if (socket == null || outputStream == null) {
            showConnectionStatus("Conecta el robot por Bluetooth para enviar el mensaje", Color.rgb(183, 28, 28));
            return;
        }

        byte[] bytes = (message + "\n").getBytes(StandardCharsets.UTF_8);
        connectionExecutor.execute(() -> {
            try {
                outputStream.write(bytes);
                outputStream.flush();
                runOnUiThread(() -> showConnectionStatus("Mensaje enviado al robot", Color.rgb(46, 125, 50)));
            } catch (IOException | SecurityException e) {
                Log.e("BluetoothMessage", "No se pudo enviar el mensaje al robot", e);
                runOnUiThread(() -> showConnectionStatus("No se pudo enviar el mensaje", Color.rgb(183, 28, 28)));
            }
        });
    }

    @Override
    protected void onDestroy() {
        robotBluetoothOutputStream = null;
        if (bluetoothAdapter != null && hasBluetoothPermissions()) {
            try {
                if (bluetoothAdapter.isDiscovering()) {
                    bluetoothAdapter.cancelDiscovery();
                }
            } catch (SecurityException e) {
                Log.w("Bluetooth", "No se pudo detener la búsqueda", e);
            }
        }
        if (receiverRegistered) {
            unregisterReceiver(discoveryResult);
            receiverRegistered = false;
        }
        closeCurrentSocket();
        connectionExecutor.shutdownNow();
        if (mCameraPreview != null) {
            mCameraPreview.releaseCamera();
            mCameraPreview = null;
            mCamera = null;
        }
        super.onDestroy();
    }

    private void startCameraPreview() {
        if (mCameraPreview != null && mCamera != null) {
            setCameraEnabled(true);
            return;
        }
        mCamera = getCameraInstance();
        if (mCamera != null) {
            mCamera.setPreviewCallback(cameraPreviewCallback);
            mCameraPreview = new CameraPreview(this, mCamera);
            FrameLayout.LayoutParams previewParams = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER);
            cameraPreviewLayout.addView(mCameraPreview, previewParams);
            cameraEnabled = true;
            NetworkExecutor.updateCameraState(true);
            updateCameraInterface(true);
        } else {
            updateCameraInterface(false);
            Toast.makeText(this, "No se pudo abrir la cámara del dispositivo", Toast.LENGTH_LONG).show();
        }
    }

    private void setCameraEnabled(boolean enabled) {
        if (enabled) {
            if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA)
                    != PackageManager.PERMISSION_GRANTED) {
                cameraPermissionLauncher.launch(android.Manifest.permission.CAMERA);
                return;
            }
            if (mCamera == null || mCameraPreview == null) {
                startCameraPreview();
                return;
            }
            try {
                mCamera.setPreviewCallback(cameraPreviewCallback);
                mCamera.startPreview();
                cameraEnabled = true;
                NetworkExecutor.updateCameraState(true);
                updateCameraInterface(true);
            } catch (RuntimeException e) {
                Log.e("CameraFeed", "No se pudo activar la cámara", e);
            }
            return;
        }

        if (mCameraPreview != null) {
            mCameraPreview.releaseCamera();
            cameraPreviewLayout.removeView(mCameraPreview);
            mCameraPreview = null;
            mCamera = null;
        } else if (mCamera != null) {
            try {
                mCamera.setPreviewCallback(null);
                mCamera.stopPreview();
                mCamera.release();
            } catch (RuntimeException e) {
                Log.e("CameraFeed", "No se pudo liberar la cámara", e);
            }
            mCamera = null;
        }
        cameraEnabled = false;
        NetworkExecutor.updateCameraState(false);
        NetworkExecutor.clearCameraFrame();
        updateCameraInterface(false);
    }

    private void updateCameraInterface(boolean enabled) {
        if (cameraPreviewLayout != null) {
            cameraPreviewLayout.setVisibility(enabled ? View.VISIBLE : View.GONE);
        }
        if (cameraToggleButton != null) {
            cameraToggleButton.setText(enabled ? "Desactivar cámara" : "Activar cámara");
        }
    }

    public Camera getCameraInstance() {
        Camera camera = null;
        try {
            camera = Camera.open();
        } catch (Exception e) {
            android.util.Log.e("MainActivity", "No se pudo abrir la cámara", e);
        }
        return camera;
    }
    private File getOutputMediaFile() {
        File picturesDirectory = getExternalFilesDir(Environment.DIRECTORY_PICTURES);
        if (picturesDirectory == null) {
            Log.e("OpenCam", "No se pudo acceder al almacenamiento de imágenes");
            return null;
        }

        File mediaStorageDir = new File(picturesDirectory, "OpenCam");
        if (!mediaStorageDir.exists() && !mediaStorageDir.mkdirs()) {
            Log.e("OpenCam", "No se pudo crear el directorio de imágenes");
            return null;
        }

        return new File(mediaStorageDir, "IMG_" + System.currentTimeMillis() + ".jpg");
    }
    public void captureCamera() {
        if (mCamera == null || !cameraEnabled) {
            Toast.makeText(this, "La cámara no está disponible", Toast.LENGTH_SHORT).show();
            return;
        }
        if (isCapturing) {
            return;
        }

        isCapturing = true;
        try {
            mCamera.takePicture(null, null, mPicture);
        } catch (RuntimeException e) {
            isCapturing = false;
            Log.e("captureCamera", "No se pudo tomar la foto", e);
            Toast.makeText(this, "No se pudo tomar la foto", Toast.LENGTH_SHORT).show();
        }
    }

}
