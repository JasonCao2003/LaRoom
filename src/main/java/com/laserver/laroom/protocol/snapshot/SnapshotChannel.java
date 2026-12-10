package com.laserver.laroom.protocol.snapshot;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;

/** The incoming and outgoing snapshot histories for one peer and one stream. */
public final class SnapshotChannel {
    public static final int MAX_BYTES = 7500;
    private static final int WINDOW = 16;

    public record Frame(int sequence, int base, int checksum, byte[] payload) {}
    private record Snapshot(int sequence, byte[] data) {}

    private final Deque<Snapshot> incoming = new ArrayDeque<>();
    private final Deque<Snapshot> outgoing = new ArrayDeque<>();
    private int latestSequence;
    private boolean readingResync;
    private boolean writingResync;
    private int nextSequence;
    private long frameCount;

    public SnapshotChannel() {
        seedReader();
        resetWriter();
    }

    public byte[] read(int sequence, int base, int checksum, byte[] payload) {
        if (payload.length > MAX_BYTES || checksum(payload) != checksum) {
            return null;
        }
        byte[] data;
        if (base == 0) {
            if (sequence != 0 && !readingResync) {
                seedReader();
                readingResync = true;
            }
            data = payload.clone();
        } else {
            Snapshot reference = find(incoming, base);
            if (reference == null) {
                return null;
            }
            data = applyDelta(reference.data, payload);
            if (data == null) {
                return null;
            }
            readingResync = false;
        }
        if (sequence != 0) {
            remember(incoming, new Snapshot(sequence, data));
            latestSequence = sequence;
        }
        return data;
    }

    public int latestSequence() {
        return latestSequence;
    }

    public Frame write(byte[] data) {
        if (data.length > MAX_BYTES) {
            return null;
        }
        byte[] snapshot = data.clone();
        if (outgoing.size() >= WINDOW) {
            if (writingResync) {
                for (int i = 0; i < WINDOW / 2; i++) {
                    outgoing.removeFirst();
                }
            } else {
                writingResync = true;
                frameCount = 0;
            }
        }

        int sequence = frameCount++ % (writingResync ? 5 : 10) == 0 ? allocateSequence() : 0;
        Snapshot reference = writingResync ? null : outgoing.peekFirst();
        byte[] payload = snapshot;
        int base = 0;
        if (reference != null) {
            if (snapshot.length == reference.data.length) {
                byte[] delta = createDelta(reference.data, snapshot);
                if (delta.length < snapshot.length) {
                    payload = delta;
                    base = reference.sequence;
                }
            }
            if (base == 0 && sequence == 0) {
                sequence = allocateSequence();
            }
        }
        if (sequence != 0) {
            remember(outgoing, new Snapshot(sequence, snapshot));
        }
        return new Frame(sequence, base, checksum(payload), payload);
    }

    public void ack(int sequence) {
        Snapshot acknowledged = find(outgoing, sequence);
        if (acknowledged == null) {
            return;
        }
        while (outgoing.peekFirst() != acknowledged) {
            outgoing.removeFirst();
        }
        writingResync = false;
    }

    public void resetWriter() {
        outgoing.clear();
        writingResync = true;
        nextSequence = 1;
        frameCount = 0;
    }

    public static int checksum(byte[] bytes) {
        int hash = 197;
        for (byte value : bytes) {
            hash = ((hash ^ Byte.toUnsignedInt(value)) * 147) & 0xff;
        }
        return hash;
    }

    private void seedReader() {
        incoming.clear();
        incoming.add(new Snapshot(1, new byte[MAX_BYTES]));
        latestSequence = 0;
    }

    private int allocateSequence() {
        nextSequence = nextSequence == 127 ? 1 : nextSequence + 1;
        return nextSequence;
    }

    private static Snapshot find(Deque<Snapshot> history, int sequence) {
        for (Snapshot snapshot : history) {
            if (snapshot.sequence == sequence) {
                return snapshot;
            }
        }
        return null;
    }

    private static void remember(Deque<Snapshot> history, Snapshot snapshot) {
        history.addLast(snapshot);
        if (history.size() > WINDOW) {
            history.removeFirst();
        }
    }

    private static byte[] applyDelta(byte[] base, byte[] delta) {
        int decodedLength = 0;
        for (int i = 0; i < delta.length; i++) {
            decodedLength += delta[i] == 0 && i + 1 < delta.length ? Byte.toUnsignedInt(delta[++i]) : 1;
            if (decodedLength > MAX_BYTES) {
                return null;
            }
        }
        byte[] data = Arrays.copyOf(base, decodedLength);
        int position = 0;
        for (int i = 0; i < delta.length; i++) {
            if (delta[i] == 0 && i + 1 < delta.length) {
                position += Byte.toUnsignedInt(delta[++i]);
            } else {
                data[position++] ^= delta[i];
            }
        }
        return data;
    }

    private static byte[] createDelta(byte[] base, byte[] data) {
        var output = new ByteArrayOutputStream(data.length);
        for (int i = 0; i < data.length;) {
            if (data[i] != base[i]) {
                output.write(data[i] ^ base[i]);
                i++;
                continue;
            }
            int start = i++;
            while (i < data.length && i - start < 255 && data[i] == base[i]) {
                i++;
            }
            output.write(0);
            output.write(i - start);
        }
        return output.toByteArray();
    }
}
