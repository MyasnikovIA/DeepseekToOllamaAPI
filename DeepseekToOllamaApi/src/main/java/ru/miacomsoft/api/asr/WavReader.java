package ru.miacomsoft.api.asr;

import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Минимальный парсер WAV (RIFF/WAVE, несжатый PCM).
 */
public final class WavReader {

    private WavReader() {}

    public static byte[] readPcm(byte[] wav) throws IOException {
        if (wav == null || wav.length < 12) {
            throw new IOException("empty or truncated audio");
        }

        if (!startsWithRiff(wav)) {
            Log.debug(LogSubsystem.CMD, "Payload is not RIFF, treating as raw PCM: " + wav.length + " bytes");
            return wav;
        }

        ByteBuffer buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);

        buf.position(0);
        expectTag(buf, "RIFF");
        buf.getInt();
        expectTag(buf, "WAVE");

        int audioFormat = -1;
        int channels = -1;
        int sampleRate = -1;
        int bitsPerSample = -1;
        int dataOffset = -1;
        int dataLength = -1;

        while (buf.remaining() >= 8) {
            String id = readTag(buf);
            int size = buf.getInt();
            int next = buf.position() + size + (size & 1);

            switch (id) {
                case "fmt " -> {
                    if (size < 16) throw new IOException("invalid 'fmt ' chunk");
                    audioFormat = buf.getShort() & 0xFFFF;
                    channels = buf.getShort() & 0xFFFF;
                    sampleRate = buf.getInt();
                    buf.getInt();
                    buf.getShort();
                    bitsPerSample = buf.getShort() & 0xFFFF;
                }
                case "data" -> {
                    dataOffset = buf.position();
                    dataLength = size;
                }
                default -> { }
            }

            if (next > wav.length) {
                if (dataOffset >= 0 && dataLength >= 0) break;
                throw new IOException("truncated WAV chunk: " + id);
            }
            buf.position(next);
        }

        if (audioFormat != 1) throw new IOException("unsupported WAV format: " + audioFormat + " (expected PCM=1)");
        if (channels != 1) throw new IOException("unsupported WAV channels: " + channels + " (expected mono=1)");
        if (bitsPerSample != 16) throw new IOException("unsupported WAV bits: " + bitsPerSample + " (expected 16)");
        if (dataOffset < 0 || dataLength < 0) throw new IOException("WAV has no 'data' chunk");
        if (dataOffset + dataLength > wav.length) throw new IOException("WAV 'data' chunk truncated");

        Log.debug(LogSubsystem.CMD, String.format("WAV parsed: %d Hz, %d ch, %d bit, %d bytes PCM",
                sampleRate, channels, bitsPerSample, dataLength));

        byte[] pcm = new byte[dataLength];
        System.arraycopy(wav, dataOffset, pcm, 0, dataLength);
        return pcm;
    }

    private static boolean startsWithRiff(byte[] data) {
        return data.length >= 4 && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F';
    }

    private static void expectTag(ByteBuffer buf, String tag) throws IOException {
        if (buf.remaining() < 4) throw new IOException("truncated RIFF header");
        byte[] b = new byte[4];
        buf.get(b);
        String got = new String(b, StandardCharsets.US_ASCII);
        if (!tag.equals(got)) throw new IOException("expected '" + tag + "' but got '" + got + "'");
    }

    private static String readTag(ByteBuffer buf) throws IOException {
        if (buf.remaining() < 4) throw new IOException("truncated chunk header");
        byte[] b = new byte[4];
        buf.get(b);
        return new String(b, StandardCharsets.US_ASCII);
    }
}