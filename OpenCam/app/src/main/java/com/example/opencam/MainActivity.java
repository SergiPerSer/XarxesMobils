package com.example.opencam;

import android.hardware.Camera;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.content.pm.PackageManager;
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
import android.widget.ImageView;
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

public class MainActivity extends AppCompatActivity {

    private FrameLayout cameraPreviewLayout;
    private ImageView truthLensView;
    private Button cameraToggleButton;
    private TextView webMessageLabel;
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
        truthLensView = findViewById(R.id.lupa_de_la_verdad);
        cameraToggleButton = findViewById(R.id.cameraToggleButton);
        webMessageLabel = findViewById(R.id.webMessageLabel);
        updateCameraInterface(false);
        cameraToggleButton.setOnClickListener(v -> setCameraEnabled(!cameraEnabled));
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
                    webMessageLabel.setText(command.substring("MESSAGE:".length()));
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
        Log.i("RobotControl", description + " (comando Wi-Fi: " + command + ")");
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
        if (truthLensView != null) {
            truthLensView.setVisibility(enabled ? View.VISIBLE : View.GONE);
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
