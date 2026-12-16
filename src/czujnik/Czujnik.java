package czujnik;

import centrala.StateofSystem;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Objects;

public class Czujnik extends Thread{
    private int port;
    private ServerSocket serverSocket;
    private volatile StateofSystem status;

    public Czujnik(int port){
        this.port = port;
    }
    public void start(String host, int port) throws IOException {
        serverSocket = new ServerSocket(port);
        nasluchuj();

    }

    public void nasluchuj() throws IOException {
        while(true){
            try(Socket socket = serverSocket.accept()){
                BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
                PrintWriter out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream()));

                String komendaCentrali = in.readLine();
                if(Objects.equals(komendaCentrali, "UZBRÓJ")){
                    status = StateofSystem.Uzbrojony;
                }
                if(Objects.equals(komendaCentrali, "ROZBRÓJ")){
                    status = StateofSystem.Rozbrojony;
                }
            }
        }

    }

    public void stop() throws IOException {
        serverSocket.close();
    }
}