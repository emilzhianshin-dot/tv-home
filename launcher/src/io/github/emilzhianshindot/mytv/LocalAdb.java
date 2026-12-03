package io.github.emilzhianshindot.mytv;

import android.content.Context;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.PKCS8EncodedKeySpec;
import javax.crypto.Cipher;

/** A single legacy ADB stream to this device. No discovery, remote hosts, or arbitrary UI commands. */
final class LocalAdb implements Closeable {
    private static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f;
    private static final int OKAY = 0x59414b4f, WRTE = 0x45545257, CLSE = 0x45534c43;
    private static final int LIMIT = 1024 * 1024;
    private static final byte[] SHA1_INFO = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};
    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;

    LocalAdb(Context context, int port) throws Exception {
        socket = new Socket();
        try {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 2500);
            socket.setSoTimeout(20000);
            in = new DataInputStream(socket.getInputStream());
            out = socket.getOutputStream();
            send(CNXN, 0x01000000, 4096, bytes("host::\0"));
            boolean signature = false, publicKey = false;
            while (true) {
                Packet packet = read();
                if (packet.command == CNXN) return;
                if (packet.command != AUTH || packet.first != 1 || packet.data.length != 20 || publicKey) {
                    throw new IOException("ADB authentication rejected or TLS required");
                }
                RSAPrivateCrtKey key = identity(context);
                if (!signature) {
                    Cipher rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding");
                    rsa.init(Cipher.ENCRYPT_MODE, key);
                    rsa.update(SHA1_INFO);
                    send(AUTH, 2, 0, rsa.doFinal(packet.data));
                    signature = true;
                } else {
                    send(AUTH, 3, 0, publicKey(key));
                    publicKey = true;
                }
            }
        } catch (Exception e) {
            socket.close();
            throw e;
        }
    }

    private static synchronized RSAPrivateCrtKey identity(Context context) throws Exception {
        android.content.SharedPreferences prefs = context.getSharedPreferences("local_adb_identity", Context.MODE_PRIVATE);
        String encoded = prefs.getString("rsa", "");
        if (!encoded.isEmpty()) {
            return (RSAPrivateCrtKey) KeyFactory.getInstance("RSA").generatePrivate(
                    new PKCS8EncodedKeySpec(Base64.decode(encoded, Base64.NO_WRAP)));
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        RSAPrivateCrtKey key = (RSAPrivateCrtKey) generator.generateKeyPair().getPrivate();
        if (!prefs.edit().putString("rsa", Base64.encodeToString(key.getEncoded(), Base64.NO_WRAP)).commit()) {
            throw new IOException("Could not save ADB identity");
        }
        return key;
    }

    static byte[] publicKey(RSAPrivateCrtKey key) {
        BigInteger modulus = key.getModulus();
        BigInteger word = BigInteger.ONE.shiftLeft(32);
        ByteBuffer data = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        data.putInt(64).putInt(modulus.modInverse(word).negate().intValue());
        putWords(data, modulus);
        putWords(data, BigInteger.ONE.shiftLeft(4096).mod(modulus));
        data.putInt(key.getPublicExponent().intValue());
        return bytes(Base64.encodeToString(data.array(), Base64.NO_WRAP) + " TV-Home@localhost\0");
    }

    private static void putWords(ByteBuffer data, BigInteger value) {
        for (int i = 0; i < 64; i++) data.putInt(value.shiftRight(i * 32).intValue());
    }

    String shell(String command) throws IOException {
        send(OPEN, 1, 0, bytes("shell:" + command + "\0"));
        Packet packet = read();
        if (packet.command != OKAY || packet.second != 1 || packet.first == 0) throw new IOException("ADB stream refused");
        int remote = packet.first;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        while (true) {
            packet = read();
            if (packet.first != remote || packet.second != 1) throw new IOException("Unexpected stream");
            if (packet.command == CLSE) {
                send(CLSE, 1, remote, new byte[0]);
                return output.toString("UTF-8");
            }
            if (packet.command != WRTE || output.size() + packet.data.length > LIMIT) throw new IOException("Invalid ADB output");
            output.write(packet.data, 0, packet.data.length);
            send(OKAY, 1, remote, new byte[0]);
        }
    }

    private void send(int command, int first, int second, byte[] payload) throws IOException {
        ByteBuffer header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(command).putInt(first).putInt(second).putInt(payload.length)
                .putInt(checksum(payload)).putInt(~command);
        out.write(header.array());
        out.write(payload);
        out.flush();
    }

    private Packet read() throws IOException {
        byte[] raw = new byte[24];
        in.readFully(raw);
        ByteBuffer header = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        int command = header.getInt(), first = header.getInt(), second = header.getInt();
        int length = header.getInt(), sum = header.getInt();
        if (header.getInt() != ~command || length < 0 || length > LIMIT) throw new IOException("Invalid ADB header");
        byte[] data = new byte[length];
        in.readFully(data);
        if (checksum(data) != sum) throw new IOException("Invalid ADB checksum");
        return new Packet(command, first, second, data);
    }

    private static int checksum(byte[] data) {
        int result = 0;
        for (byte value : data) result += value & 0xFF;
        return result;
    }

    private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }

    @Override public void close() throws IOException { socket.close(); }

    private static final class Packet {
        final int command, first, second;
        final byte[] data;

        Packet(int command, int first, int second, byte[] data) {
            this.command = command;
            this.first = first;
            this.second = second;
            this.data = data;
        }
    }
}
