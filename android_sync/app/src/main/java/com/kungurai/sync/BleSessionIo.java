package com.kungurai.sync;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;

/** Android-free, per-connection callback rendezvous and bounded notification stream. */
final class BleSessionIo {
    enum Kind { READY, CONNECT, MTU, SERVICES, DESCRIPTOR, WRITE }

    static final int MAX_LINE_BYTES = 65536; // bounded single JSON line from the device
    static final int MAX_NOTIFICATION_BYTES = 514; // ATT MTU 517 minus its header
    static final int MAX_EVENTS = 1024;
    static final int MAX_QUEUED_BYTES = 512 * 1024;

    static final class Pending {
        final Kind kind;
        final Object target;
        Integer status;

        Pending(Kind kind, Object target) { this.kind = kind; this.target = target; }
    }

    static final class Event {
        final String line;
        final byte[] data;

        Event(String line, byte[] data) { this.line = line; this.data = data; }
        int bytes() { return data == null ? line.length() * 2 : data.length; }
    }

    private final ArrayDeque<Event> events = new ArrayDeque<>();
    private final byte[] line = new byte[MAX_LINE_BYTES];
    private int lineBytes, queuedBytes;
    private Pending pending;
    private Exception failure;
    private boolean cancelled;

    synchronized void check() throws Exception {
        if (cancelled || Thread.currentThread().isInterrupted())
            throw new InterruptedException("Передача отменена");
        if (failure != null) throw failure;
    }

    synchronized void fail(Exception error) {
        if (failure == null) failure = error;
        events.clear();
        queuedBytes = lineBytes = 0;
        notifyAll();
    }

    synchronized void cancel() {
        cancelled = true;
        fail(new InterruptedException("Передача отменена"));
    }

    synchronized Pending begin(Kind kind, Object target) throws Exception {
        check();
        if (pending != null) throw new IOException("BLE: операция уже выполняется");
        pending = new Pending(kind, target);
        return pending;
    }

    synchronized boolean complete(Kind kind, Object target, int status) {
        if (failure != null || cancelled || pending == null || pending.status != null
                || pending.kind != kind || pending.target != target) return false;
        pending.status = status;
        notifyAll();
        return true;
    }

    synchronized int await(Pending operation, long timeoutMs, String what) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        for (;;) {
            check();
            if (pending != operation) throw new IOException("BLE: неверная операция");
            if (operation.status != null) {
                pending = null;
                return operation.status;
            }
            long left = deadline - System.nanoTime();
            if (left <= 0) {
                // Never reuse this connection after a timeout: its late callback has no request ID.
                fail(new IOException(what + ": тайм-аут; повторите передачу"));
                check();
            }
            TimeUnit.NANOSECONDS.timedWait(this, left);
        }
    }

    synchronized void requireIdle() throws Exception {
        check();
        if (!events.isEmpty() || lineBytes != 0)
            throw new IOException("BLE: неожиданные данные между командами");
    }

    synchronized void control(byte[] value) {
        if (failure != null || cancelled) return;
        try {
            validateNotification(value);
            for (byte b : value) {
                if (b == '\n') {
                    int count = lineBytes;
                    if (count > 0 && line[count - 1] == '\r') count--;
                    if (count == 0) throw new IOException("BLE: пустой ответ устройства");
                    String text = StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(line, 0, count)).toString();
                    lineBytes = 0;
                    enqueue(new Event(text, null));
                } else {
                    if (lineBytes == line.length)
                        throw new IOException("BLE: ответ устройства слишком длинный");
                    line[lineBytes++] = b;
                }
            }
        } catch (CharacterCodingException e) {
            fail(new IOException("BLE: повреждённый UTF-8 в ответе устройства", e));
        } catch (IOException e) {
            fail(e);
        }
    }

    synchronized void data(byte[] value) {
        if (failure != null || cancelled) return;
        try {
            validateNotification(value);
            if (value.length <= 4) throw new IOException("BLE: пустой или короткий пакет файла");
            enqueue(new Event(null, value.clone()));
        } catch (IOException e) {
            fail(e);
        }
    }

    private static void validateNotification(byte[] value) throws IOException {
        if (value == null || value.length == 0 || value.length > MAX_NOTIFICATION_BYTES)
            throw new IOException("BLE: неверный размер уведомления");
    }

    private void enqueue(Event event) throws IOException {
        if (events.size() >= MAX_EVENTS || queuedBytes + event.bytes() > MAX_QUEUED_BYTES)
            throw new IOException("BLE: очередь приёма переполнена; повторите передачу");
        events.addLast(event);
        queuedBytes += event.bytes();
        notifyAll();
    }

    synchronized Event poll(long timeoutMs) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        for (;;) {
            check();
            Event event = events.pollFirst();
            if (event != null) {
                queuedBytes -= event.bytes();
                return event;
            }
            long left = deadline - System.nanoTime();
            if (left <= 0) return null;
            TimeUnit.NANOSECONDS.timedWait(this, left);
        }
    }
}
