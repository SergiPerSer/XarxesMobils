package com.example.opencam;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.ServerSocket;
import java.net.Socket;

public class NetworkExecutor extends Thread {
    private static final int HTTP_SERVER_PORT = 8080;
    private static volatile byte[] latestCameraFrame;
    private static volatile boolean cameraEnabled;
    private final Context appContext;
    private final Handler commandHandler;

    static void updateCameraFrame(byte[] frame) {
        latestCameraFrame = frame;
    }

    static void updateCameraState(boolean enabled) {
        cameraEnabled = enabled;
    }

    static void clearCameraFrame() {
        latestCameraFrame = null;
        cameraEnabled = false;
    }

    public NetworkExecutor(Context context, Handler commandHandler) {
        this.appContext = context.getApplicationContext();
        this.commandHandler = commandHandler;
    }

    @Override
    public void run() {
        Socket scliente = null;
        ServerSocket unSocket = null;
        while (true) {
            try {
                unSocket = new ServerSocket(HTTP_SERVER_PORT); //Creamos el puerto
                scliente = unSocket.accept(); //Aceptando conexiones del navegador Web
                BufferedReader in = new BufferedReader(new InputStreamReader(scliente.getInputStream()));
                PrintStream out = new PrintStream(new BufferedOutputStream(scliente.getOutputStream()));

                String requestLine = in.readLine();
                String[] requestParts = requestLine == null ? new String[0] : requestLine.split(" ");
                if (requestParts.length < 2 || !"GET".equalsIgnoreCase(requestParts[0])) {
                    writeResponse(out, 400, "text/plain; charset=utf-8", "Solicitud no válida");
                } else {
                    String requestTarget = requestParts[1];
                    String path = requestTarget.split("\\?", 2)[0];
                    Log.v("NetworkExecutor", "Ruta solicitada: " + path);
                    if ("/".equals(path) || "/index.html".equals(path)) {
                        writeAsset(out, "index.html", "text/html; charset=utf-8");
                    } else if ("/message".equalsIgnoreCase(path)) {
                        String message = Uri.parse(requestTarget).getQueryParameter("text");
                        if (message == null) {
                            message = "";
                        }
                        message = message.trim();
                        if (message.length() > 500) {
                            message = message.substring(0, 500);
                        }
                        commandHandler.obtainMessage(0, "MESSAGE:" + message).sendToTarget();
                        writeAsset(out, "index.html", "text/html; charset=utf-8");
                    } else if ("/status".equalsIgnoreCase(path)) {
                        String state = cameraEnabled ? "online;camera:on" : "online;camera:off";
                        writeResponse(out, 200, "text/plain; charset=utf-8", state);
                    } else if ("/camera.jpg".equalsIgnoreCase(path)) {
                        byte[] frame = latestCameraFrame;
                        if (frame == null) {
                            writeResponse(out, 503, "text/plain; charset=utf-8", "Feed de cámara no disponible");
                        } else {
                            writeResponse(out, 200, "image/jpeg", frame);
                        }
                    } else {
                        String robotCommand = getRobotCommand(path);
                        if (robotCommand == null) {
                            writeResponse(out, 404, "text/plain; charset=utf-8", "Comando desconocido");
                        } else {
                            commandHandler.obtainMessage(0, robotCommand).sendToTarget();
                            writeAsset(out, "index.html", "text/html; charset=utf-8");
                        }
                    }
                }
            } catch (IOException e) {
                Log.e("NetworkExecutor", "Error procesando la conexión", e);
            } finally {
                try {
                    if (scliente != null) {
                        scliente.close();
                    }
                    if (unSocket != null) {
                        unSocket.close();
                    }
                } catch (IOException e) {
                    Log.e("NetworkExecutor", "Error cerrando la conexión", e);
                }
            }
        }
    }

    private String getRobotCommand(String path) {
        switch (path.toLowerCase(java.util.Locale.ROOT)) {
            case "/forward":
                return "w";
            case "/backward":
                return "s";
            case "/left":
                return "a";
            case "/right":
                return "d";
            case "/lateral-left":
                return "q";
            case "/lateral-right":
                return "e";
            case "/stop":
                return "0";
            case "/camera":
                return "CAMERA";
            case "/camera/on":
                return "CAMERA_ON";
            case "/camera/off":
                return "CAMERA_OFF";
            default:
                return null;
        }
    }

    private void writeResponse(PrintStream out, int statusCode, String contentType, String body) {
        byte[] bodyBytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        writeResponse(out, statusCode, contentType, bodyBytes);
    }

    private void writeAsset(PrintStream out, String assetName, String contentType) {
        try (InputStream input = appContext.getAssets().open(assetName);
             ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[4096];
            int bytesRead;
            while ((bytesRead = input.read(chunk)) != -1) {
                buffer.write(chunk, 0, bytesRead);
            }
            writeResponse(out, 200, contentType, buffer.toByteArray());
        } catch (IOException e) {
            Log.e("NetworkExecutor", "No se pudo leer el asset " + assetName, e);
            writeResponse(out, 500, "text/plain; charset=utf-8", "No se pudo cargar la página");
        }
    }

    private void writeResponse(PrintStream out, int statusCode, String contentType, byte[] bodyBytes) {
        out.print(getHTTP_Header(statusCode, contentType, bodyBytes.length));
        out.write(bodyBytes, 0, bodyBytes.length);
        out.flush();
    }

    private String getHTTP_Header(int headerStatusCode, String headerContentType, int headerFileLength) {
        String result = getHTTP_HeaderStatus(headerStatusCode) +
                "\r\n" +
                getHTTP_HeaderContentLength(headerFileLength) +
                getHTTP_HeaderContentType(headerContentType) +
                "Cache-Control: no-store, no-cache, must-revalidate\r\n" +
                "\r\n";
        return result;
    }

    private String getHTTP_HeaderStatus(int statusCode) {
        switch (statusCode) {
            case 200:
                return "HTTP/1.1 200 OK";
            case 400:
                return "HTTP/1.1 400 Bad Request";
            case 404:
                return "HTTP/1.1 404 Not Found";
            case 500:
                return "HTTP/1.1 500 Internal Server Error";
            case 503:
                return "HTTP/1.1 503 Service Unavailable";
            default:
                return "HTTP/1.1 " + statusCode + " Unknown Status";
        }
    }

    private String getHTTP_HeaderContentLength(int contentLength) {
        return "Content-Length: " + contentLength + "\r\n";
    }

    private String getHTTP_HeaderContentType(String contentType) {
        return "Content-Type: " + contentType + "\r\n";
    }
}
