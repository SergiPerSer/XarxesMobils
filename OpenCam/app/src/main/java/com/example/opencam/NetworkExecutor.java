package com.example.opencam;

import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.StringTokenizer;

public class NetworkExecutor extends Thread {
    public void run() {
        final int HTTP_SERVER_PORT = 8080;
        Socket scliente = null;
        ServerSocket unSocket = null;
        while (true) {
            try {
                unSocket = new ServerSocket(HTTP_SERVER_PORT); //Creamos el puerto
                scliente = unSocket.accept(); //Aceptando conexiones del navegador Web
                System.setProperty("line.separator", "\r\n");
                //Creamos los objetos para leer y escribir en el socket
                BufferedReader in = new BufferedReader(new
                        InputStreamReader(scliente.getInputStream()));
                PrintStream out = new PrintStream(new
                        BufferedOutputStream(scliente.getOutputStream()));
                //Leemos el comando que ha sido enviado por el servidor web
                //Ejemplo de comando: GET /index.html HTTP\1.0
                String cadena = in.readLine();
                StringTokenizer st = new StringTokenizer(cadena);
                String commandString = st.nextToken().toUpperCase();
                if (commandString.equals("GET")) {
                    String urlObjectString = st.nextToken();
                    Log.v("urlObjectString", urlObjectString);

    private String getHTTP_Header(int headerStatusCode, String headerContentType, int
    headerFileLength) {
        String result = getHTTP_HeaderStatus(headerStatusCode) +
                "\r\n" +
                getHTTP_HeaderContentLength(headerFileLength)+
                getHTTP_HeaderContentType(headerContentType)+
                "\r\n";
        return result;
    }
}