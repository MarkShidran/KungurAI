package com.kungurai.sync;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.zip.CRC32;

/** Standalone JVM regression tests; no Android runtime, JUnit dependency or Gradle build needed. */
public final class BleRobustnessTest {
    private static int passed;
    private static final String NAME = "20261031_120000_NOTE.wav";
    private interface Checked { void run() throws Exception; }

    public static void main(String[] args) throws Exception {
        passed = 0;
        test("UTF-8 survives every notification split", () -> {
            String text = "{\"ev\":\"hello\",\"key\":\"ключ 🔑\"}";
            byte[] bytes = (text + "\n").getBytes(StandardCharsets.UTF_8);
            for (int split = 1; split < bytes.length; split++) {
                BleSessionIo io = new BleSessionIo();
                io.control(Arrays.copyOfRange(bytes, 0, split));
                check(io.poll(0) == null, "partial line emitted");
                io.control(Arrays.copyOfRange(bytes, split, bytes.length));
                equal(text, io.poll(0).line);
                io.requireIdle();
            }
        });
        test("one-byte UTF-8 fragments and multiple CRLF lines", () -> {
            BleSessionIo io = new BleSessionIo();
            for (byte b : "ёж\n".getBytes(StandardCharsets.UTF_8)) io.control(new byte[]{b});
            io.control("one\r\ntwo\n".getBytes(StandardCharsets.UTF_8));
            equal("ёж", io.poll(0).line);
            equal("one", io.poll(0).line);
            equal("two", io.poll(0).line);
        });
        test("malformed and truncated UTF-8 fail", () -> {
            for (byte[] bytes : new byte[][]{{(byte) 0xc3, 0x28, '\n'}, {(byte) 0xe2, '\n'}}) {
                BleSessionIo io = new BleSessionIo();
                io.control(bytes);
                fails(IOException.class, io::check);
            }
        });
        test("unterminated control line is bounded", () -> {
            BleSessionIo io = new BleSessionIo();
            byte[] block = new byte[512];
            Arrays.fill(block, (byte) 'a');
            for (int i = 0; i < BleSessionIo.MAX_LINE_BYTES / block.length; i++) io.control(block);
            io.check();
            io.control(new byte[]{'a'});
            fails(IOException.class, io::check);
        });
        test("control lines at the exact limit work", () -> {
            BleSessionIo io = new BleSessionIo();
            byte[] block = new byte[512];
            Arrays.fill(block, (byte) 'a');
            for (int i = 0; i < BleSessionIo.MAX_LINE_BYTES / block.length; i++) io.control(block);
            io.control(new byte[]{'\n'});
            equal(BleSessionIo.MAX_LINE_BYTES, io.poll(0).line.length());
        });
        test("blank and oversized notifications fail", () -> {
            for (byte[] value : new byte[][]{null, new byte[0], new byte[515], new byte[]{'\n'}}) {
                BleSessionIo io = new BleSessionIo();
                io.control(value);
                fails(IOException.class, io::check);
            }
        });
        test("DATA and CTRL preserve callback order and copy bytes", () -> {
            BleSessionIo io = new BleSessionIo();
            byte[] data = packet(0, new byte[]{3});
            io.data(data);
            data[4] = 9;
            io.control("eof\n".getBytes(StandardCharsets.UTF_8));
            io.data(packet(1, new byte[]{4}));
            equal((byte) 3, io.poll(0).data[4]);
            equal("eof", io.poll(0).line);
            equal((byte) 4, io.poll(0).data[4]);
        });
        test("short DATA notifications fail", () -> {
            for (byte[] value : new byte[][]{null, new byte[0], new byte[4], new byte[515]}) {
                BleSessionIo io = new BleSessionIo();
                io.data(value);
                fails(IOException.class, io::check);
            }
        });
        test("event overflow fails without silently dropping data", () -> {
            BleSessionIo io = new BleSessionIo();
            for (int i = 0; i < BleSessionIo.MAX_EVENTS; i++) io.data(packet(i, new byte[]{1}));
            io.check();
            io.data(packet(1024, new byte[]{1}));
            fails(IOException.class, () -> io.poll(0));
        });
        test("byte budget bounds large CTRL responses", () -> {
            BleSessionIo io = new BleSessionIo();
            byte[] block = new byte[512];
            Arrays.fill(block, (byte) 'a');
            for (int i = 0; i <= BleSessionIo.MAX_QUEUED_BYTES / (2 * BleSessionIo.MAX_LINE_BYTES); i++) {
                for (int j = 0; j < BleSessionIo.MAX_LINE_BYTES / block.length; j++) io.control(block);
                io.control(new byte[]{'\n'});
            }
            fails(IOException.class, io::check);
        });
        test("draining releases the notification budget", () -> {
            BleSessionIo io = new BleSessionIo();
            for (int i = 0; i < 2 * BleSessionIo.MAX_EVENTS; i++) {
                io.data(packet(i, new byte[]{1}));
                check(io.poll(0) != null, "missing packet");
            }
            io.requireIdle();
        });
        test("commands cannot skip queued or incomplete replies", () -> {
            BleSessionIo io = new BleSessionIo();
            io.control("partial".getBytes(StandardCharsets.UTF_8));
            fails(IOException.class, io::requireIdle);
            io.control(new byte[]{'\n'});
            fails(IOException.class, io::requireIdle);
            io.poll(0);
            io.requireIdle();
        });
        test("GATT callback must match operation kind and target", () -> {
            BleSessionIo io = new BleSessionIo();
            Object descriptor = new Object();
            BleSessionIo.Pending pending = io.begin(BleSessionIo.Kind.DESCRIPTOR, descriptor);
            check(!io.complete(BleSessionIo.Kind.MTU, null, 0), "stale MTU completed descriptor");
            check(!io.complete(BleSessionIo.Kind.DESCRIPTOR, new Object(), 0), "wrong CCCD completed");
            check(io.complete(BleSessionIo.Kind.DESCRIPTOR, descriptor, 5), "callback rejected");
            check(!io.complete(BleSessionIo.Kind.DESCRIPTOR, descriptor, 0), "duplicate overwrote status");
            equal(5, io.await(pending, 100, "CCCD"));
        });
        test("callback arriving before wait retains its failure status", () -> {
            BleSessionIo io = new BleSessionIo();
            Object ctrl = new Object();
            BleSessionIo.Pending pending = io.begin(BleSessionIo.Kind.WRITE, ctrl);
            io.complete(BleSessionIo.Kind.WRITE, ctrl, 133);
            equal(133, io.await(pending, 100, "LIST"));
            check(!io.complete(BleSessionIo.Kind.WRITE, ctrl, 0), "stray callback saved a permit");
            BleSessionIo.Pending next = io.begin(BleSessionIo.Kind.SERVICES, null);
            io.complete(BleSessionIo.Kind.SERVICES, null, 0);
            equal(0, io.await(next, 100, "services"));
        });
        test("timeout poisons connection and rejects late callback/reuse", () -> {
            BleSessionIo io = new BleSessionIo();
            BleSessionIo.Pending pending = io.begin(BleSessionIo.Kind.WRITE, NAME);
            fails(IOException.class, () -> io.await(pending, 0, "GET"));
            check(!io.complete(BleSessionIo.Kind.WRITE, NAME, 0), "late callback accepted");
            fails(IOException.class, () -> io.begin(BleSessionIo.Kind.WRITE, NAME));
        });
        test("simultaneous GATT requests are rejected", () -> {
            BleSessionIo io = new BleSessionIo();
            io.begin(BleSessionIo.Kind.MTU, null);
            fails(IOException.class, () -> io.begin(BleSessionIo.Kind.SERVICES, null));
        });
        test("disconnect wins over queued data and completed operation", () -> {
            BleSessionIo io = new BleSessionIo();
            BleSessionIo.Pending pending = io.begin(BleSessionIo.Kind.WRITE, NAME);
            io.complete(BleSessionIo.Kind.WRITE, NAME, 0);
            io.data(packet(0, new byte[]{1}));
            io.fail(new IOException("radio off"));
            fails(IOException.class, () -> io.await(pending, 100, "write"));
            fails(IOException.class, () -> io.poll(0));
        });
        test("cancel wakes every operation kind", () -> {
            for (BleSessionIo.Kind kind : BleSessionIo.Kind.values()) {
                BleSessionIo io = new BleSessionIo();
                BleSessionIo.Pending pending = io.begin(kind, NAME);
                wakes(io, () -> io.await(pending, 60_000, "wait"), true);
            }
        });
        test("cancel wakes response wait and is idempotent", () -> {
            BleSessionIo io = new BleSessionIo();
            wakes(io, () -> io.poll(60_000), true);
            io.cancel();
            fails(InterruptedException.class, io::check);
            io.control("late\n".getBytes(StandardCharsets.UTF_8));
            fails(InterruptedException.class, () -> io.poll(0));
        });
        test("cancel rejects late success and error callbacks for every operation", () -> {
            for (BleSessionIo.Kind kind : BleSessionIo.Kind.values()) {
                BleSessionIo io = new BleSessionIo();
                Object target = new Object();
                BleSessionIo.Pending pending = io.begin(kind, target);
                io.cancel();
                check(!io.complete(kind, target, 0), "success callback revived cancelled operation");
                check(!io.complete(kind, target, 133), "error callback revived cancelled operation");
                fails(InterruptedException.class, () -> io.await(pending, 100, "cancelled"));
                fails(InterruptedException.class, () -> io.begin(kind, target));
            }
        });
        test("cancel wins over a callback already delivered before await", () -> {
            for (BleSessionIo.Kind kind : BleSessionIo.Kind.values()) {
                BleSessionIo io = new BleSessionIo();
                BleSessionIo.Pending pending = io.begin(kind, NAME);
                check(io.complete(kind, NAME, 0), "initial callback not delivered");
                io.cancel();
                io.data(packet(0, new byte[]{1}));
                io.control("late\n".getBytes(StandardCharsets.UTF_8));
                fails(InterruptedException.class, () -> io.await(pending, 100, "cancelled"));
                fails(InterruptedException.class, () -> io.poll(0));
            }
        });
        test("repeated close callbacks cannot replace cancellation or affect a fresh attempt", () -> {
            BleSessionIo old = new BleSessionIo();
            old.begin(BleSessionIo.Kind.WRITE, NAME);
            old.fail(new IOException("disconnected"));
            old.cancel();
            old.fail(new IOException("closed"));
            old.cancel();
            BleSessionIo fresh = new BleSessionIo();
            BleSessionIo.Pending pending = fresh.begin(BleSessionIo.Kind.WRITE, NAME);
            check(!old.complete(BleSessionIo.Kind.WRITE, NAME, 0), "old callback accepted after close");
            fails(InterruptedException.class, old::check);
            check(fresh.complete(BleSessionIo.Kind.WRITE, NAME, 7), "fresh callback rejected");
            equal(7, fresh.await(pending, 100, "new attempt"));
        });
        test("disconnect wakes response wait", () -> {
            BleSessionIo io = new BleSessionIo();
            wakes(io, () -> io.poll(60_000), false);
        });
        test("interrupt cancels response wait", () -> {
            Thread.currentThread().interrupt();
            try { fails(InterruptedException.class, () -> new BleSessionIo().poll(0)); }
            finally { Thread.interrupted(); }
        });
        test("firmware commands and names remain compatible", () -> {
            for (String name : new String[]{NAME, "20261031_120000_MEET_p01.wav", "a.wav"}) {
                equal(name, BleProtocol.name(name));
                BleProtocol.command("GET " + name + " 0");
                BleProtocol.command("ACK " + name);
            }
            for (String command : new String[]{"HELLO", "LIST", "BYE"})
                equal(command, new String(BleProtocol.command(command), StandardCharsets.UTF_8));
            BleProtocol.format("ogg");
            BleProtocol.format("wav");
        });
        test("cloud receipts pass the outbound GATT validator; unsupported commands are rejected", () -> {
            for (String cmd : new String[]{"CLOUD " + NAME + " 202", "CLOUD " + NAME + " 200"})
                equal(cmd, new String(BleProtocol.command(cmd), StandardCharsets.UTF_8));
            for (String cmd : new String[]{"CLOUD ../bad.wav 200", "CLOUD " + NAME + " 500", "CLOUD " + NAME,
                    "ALIST", "ANN 20261106_141016_MEET", "AACK m 1", "ACLOUD m 1", "hello", "HELLO extra"})
                fails(IOException.class, () -> BleProtocol.command(cmd));
        });
        test("clock sync is capability gated and uses UTC seconds", () -> {
            check(BleProtocol.timeCommand(0, 1794869100123L) == null, "old firmware got TIME");
            equal("TIME 1794869100", BleProtocol.timeCommand(1, 1794869100123L));
            for (long ms : new long[]{0, -1, 1704067199999L, 4102444800000L, Long.MAX_VALUE})
                check(BleProtocol.timeCommand(1, ms) == null, "invalid phone clock accepted");
            for (long seconds : new long[]{1704067200L, 1794869100L, 4102444799L}) {
                String cmd = BleProtocol.timeCommand(1, seconds * 1000L);
                equal("TIME " + seconds, new String(BleProtocol.command(cmd), StandardCharsets.UTF_8));
            }
        });
        test("TIME rejects truncation overflow and command injection", () -> {
            for (String cmd : new String[]{"TIME", "TIME ", "TIME 0", "TIME -1794869100",
                    "TIME +1794869100", "TIME 1704067199", "TIME 4102444800", "TIME 99999999999999999999999",
                    "TIME 1794869100 extra", "TIME 1794869100\nHELLO", "TIME  1794869100"})
                fails(IOException.class, () -> BleProtocol.command(cmd));
        });
        test("path and command injection are rejected", () -> {
            for (String name : new String[]{"../a.wav", "a/evil.wav", "a\\evil.wav", ".hidden.wav", "a..wav",
                    "a\nACK x.wav", "a b.wav", "a\u0000.wav", "a\".wav", "a.ogg", "a".repeat(60) + ".wav"})
                fails(IOException.class, () -> BleProtocol.name(name));
            for (String command : new String[]{"LIST\nBYE", "GET " + NAME + " -1", "GET " + NAME + " 2147483648",
                    "ACK " + NAME + " BYE", "HELLO ", "GET " + NAME + " +1", "GET " + NAME + " 1.5"})
                fails(IOException.class, () -> BleProtocol.command(command));
            fails(IOException.class, () -> BleProtocol.format("../../x"));
        });
        test("file size and resume offsets are bounded", () -> {
            BleProtocol.size(0);
            BleProtocol.size(Integer.MAX_VALUE);
            fails(IOException.class, () -> BleProtocol.size(-1));
            fails(IOException.class, () -> BleProtocol.size(1L + Integer.MAX_VALUE));
            fails(IOException.class, () -> new BleProtocol.Transfer(NAME, 3, 4));
            fails(IOException.class, () -> new BleProtocol.Transfer(NAME, 3, -1));
        });
        test("contiguous transfer validates real CRC", () -> {
            byte[] body = "recording".getBytes(StandardCharsets.UTF_8);
            CRC32 crc = new CRC32();
            crc.update(body);
            BleProtocol.Transfer transfer = new BleProtocol.Transfer(NAME, body.length, 0);
            transfer.packet(packet(0, Arrays.copyOfRange(body, 0, 3)));
            transfer.packet(packet(3, Arrays.copyOfRange(body, 3, body.length)));
            check(!transfer.complete(), "size alone completed file");
            transfer.eof(NAME, body.length, String.format("%08x", crc.getValue()));
            check(transfer.complete(), "complete file not recognized");
            transfer.verify(body.length, crc.getValue());
            fails(IOException.class, () -> transfer.verify(body.length, 0));
            fails(IOException.class, () -> transfer.verify(body.length - 1, crc.getValue()));
        });
        test("disconnect and resume validate CRC over the saved prefix plus new tail", () -> {
            byte[] body = new byte[1500];
            for (int i = 0; i < body.length; i++) body[i] = (byte) (i * 31 + 17);
            int split = 377;
            Path part = Files.createTempFile("kungur-ble-resume-", ".part");
            try {
                BleProtocol.Transfer first = new BleProtocol.Transfer(NAME, body.length, 0);
                byte[] prefix = packet(0, Arrays.copyOfRange(body, 0, split));
                first.packet(prefix);
                try (RandomAccessFile file = new RandomAccessFile(part.toFile(), "rw")) {
                    file.write(prefix, 4, prefix.length - 4);
                    file.getFD().sync();
                }
                BleSessionIo disconnected = new BleSessionIo();
                disconnected.fail(new IOException("radio off"));
                fails(IOException.class, disconnected::check);
                check(!first.complete(), "interrupted prefix marked complete");

                BleProtocol.Transfer resumed = new BleProtocol.Transfer(NAME, body.length, Files.size(part));
                resumed.eof(NAME, body.length, String.format("%08x", crc(body)));
                try (RandomAccessFile file = new RandomAccessFile(part.toFile(), "rw")) {
                    file.seek(resumed.received());
                    for (int offset = split; offset < body.length; offset += 257) {
                        byte[] packet = packet(offset, Arrays.copyOfRange(body, offset, Math.min(offset + 257, body.length)));
                        resumed.packet(packet);
                        file.write(packet, 4, packet.length - 4);
                    }
                    file.getFD().sync();
                }
                check(Arrays.equals(body, Files.readAllBytes(part)), "resumed file differs from original");
                resumed.verify(Files.size(part), crc(Files.readAllBytes(part)));
                long tailOnlyCrc = crc(Arrays.copyOfRange(body, split, body.length));
                fails(IOException.class, () -> resumed.verify(body.length, tailOnlyCrc));
            } finally { Files.deleteIfExists(part); }
        });
        test("same-length corrupt resume prefix fails CRC and prevents ACK or BYE", () -> {
            byte[] body = "saved-prefix-and-received-tail".getBytes(StandardCharsets.UTF_8);
            byte[] corrupt = body.clone();
            corrupt[0] ^= 1;
            int split = 12;
            BleProtocol.Transfer resumed = new BleProtocol.Transfer(NAME, body.length, split);
            resumed.packet(packet(split, Arrays.copyOfRange(body, split, body.length)));
            resumed.eof(NAME, body.length, String.format("%08x", crc(body)));
            List<String> actions = new ArrayList<>();
            BleProtocol.Files<String> files = new BleProtocol.Files<String>() {
                public boolean have(String name) { return false; }
                public void fetch(String name) throws Exception { resumed.verify(corrupt.length, crc(corrupt)); }
                public void acknowledge(String name) { actions.add("ack"); }
                public void finish() { actions.add("bye"); }
            };
            fails(IOException.class, () -> BleProtocol.receiveAll(Collections.singletonList(NAME), files));
            check(actions.isEmpty(), "corrupt resumed file was acknowledged");
        });
        test("fully resumed file verifies unsigned full-file CRC without tail packets", () -> {
            byte[] body = "123456789".getBytes(StandardCharsets.UTF_8);
            equal(0xcbf43926L, crc(body)); // standard CRC-32 test vector, high bit set
            BleProtocol.Transfer resumed = new BleProtocol.Transfer(NAME, body.length, body.length);
            resumed.eof(NAME, body.length, "cbf43926");
            resumed.verify(body.length, crc(body));
            fails(IOException.class, () -> resumed.verify(body.length, 0));
        });
        test("EOF before tail DATA waits for remaining bytes", () -> {
            BleProtocol.Transfer transfer = new BleProtocol.Transfer(NAME, 6, 3);
            transfer.eof(NAME, 6, "00000000");
            check(!transfer.complete(), "early EOF completed partial file");
            transfer.packet(packet(3, new byte[]{1, 2, 3}));
            check(transfer.complete(), "tail data not accepted after EOF");
        });
        test("missing tail never verifies despite EOF", () -> {
            BleProtocol.Transfer transfer = new BleProtocol.Transfer(NAME, 6, 3);
            transfer.eof(NAME, 6, "12345678");
            fails(IOException.class, () -> transfer.verify(6, 0x12345678L));
        });
        test("empty and fully resumed files still require EOF", () -> {
            for (long size : new long[]{0, 20}) {
                BleProtocol.Transfer transfer = new BleProtocol.Transfer(NAME, size, size);
                check(!transfer.complete(), "resume without EOF");
                transfer.eof(NAME, size, "00000000");
                check(transfer.complete(), "complete resume not accepted");
            }
        });
        test("gaps duplicates overlaps overflow and unsigned offsets fail before write", () -> {
            for (byte[] packet : new byte[][]{packet(1, new byte[]{1}), packet(0xffffffffL, new byte[]{1}),
                    packet(0, new byte[]{1, 2, 3, 4}), new byte[4], new byte[515]}) {
                BleProtocol.Transfer transfer = new BleProtocol.Transfer(NAME, 3, 0);
                fails(IOException.class, () -> transfer.packet(packet));
                equal(0L, transfer.received());
            }
            BleProtocol.Transfer transfer = new BleProtocol.Transfer(NAME, 3, 0);
            transfer.packet(packet(0, new byte[]{1, 2}));
            fails(IOException.class, () -> transfer.packet(packet(0, new byte[]{1, 2})));
            fails(IOException.class, () -> transfer.packet(packet(1, new byte[]{2, 3})));
            equal(2L, transfer.received());
        });
        test("EOF validates name size CRC and duplicates", () -> {
            BleProtocol.Transfer transfer = new BleProtocol.Transfer(NAME, 3, 3);
            fails(IOException.class, () -> transfer.eof("other.wav", 3, "00000000"));
            fails(IOException.class, () -> transfer.eof(NAME, 4, "00000000"));
            for (String crc : new String[]{null, "", "-1", "100000000", "xyz12345", "0x123456"})
                fails(IOException.class, () -> transfer.eof(NAME, 3, crc));
            transfer.eof(NAME, 3, "ABCD1234");
            fails(IOException.class, () -> transfer.eof(NAME, 3, "ABCD1234"));
            fails(IOException.class, () -> BleProtocol.sameName(NAME, "other.wav"));
        });
        test("ACK follows durable receipt and BYE follows all ACKs", () -> {
            FakeFiles files = new FakeFiles();
            files.durable.add("cached");
            equal(2, BleProtocol.receiveAll(Arrays.asList("cached", "new"), files));
            equal(Arrays.asList("ack cached", "commit new", "schedule new", "ack new", "bye"), files.events);
        });
        test("failed fetch after one success prevents ACK and BYE", () -> {
            FakeFiles files = new FakeFiles();
            files.failFetch = "bad";
            fails(IOException.class, () -> BleProtocol.receiveAll(Arrays.asList("good", "bad", "later"), files));
            equal(Arrays.asList("commit good", "schedule good", "ack good"), files.events);
        });
        test("fetch returning without durable commit cannot ACK", () -> {
            FakeFiles files = new FakeFiles();
            files.skipCommit = true;
            fails(IOException.class, () -> BleProtocol.receiveAll(Collections.singletonList("bad"), files));
            check(files.events.isEmpty(), "ACK or BYE without commit");
        });
        test("ACK error and cancellation prevent BYE", () -> {
            FakeFiles failed = new FakeFiles();
            failed.failAck = true;
            fails(IOException.class, () -> BleProtocol.receiveAll(Collections.singletonList("a"), failed));
            check(!failed.events.contains("bye"), "BYE after ACK failure");
            FakeFiles cancelled = new FakeFiles();
            cancelled.cancel = true;
            fails(InterruptedException.class, () -> BleProtocol.receiveAll(Collections.singletonList("a"), cancelled));
            check(cancelled.events.isEmpty(), "protocol advanced after cancellation");
        });
        test("cancellation after commit preserves recovery and prevents ACK or BYE", () -> {
            FakeFiles files = new FakeFiles();
            files.cancelAfterCommit = true;
            fails(InterruptedException.class, () -> BleProtocol.receiveAll(Collections.singletonList(NAME), files));
            equal(Arrays.asList("commit " + NAME, "schedule " + NAME), files.events);
            check(files.durable.contains(NAME), "cancellation discarded the durable receipt");
        });
        test("BYE failure propagates and empty list may finish", () -> {
            FakeFiles files = new FakeFiles();
            equal(0, BleProtocol.receiveAll(Collections.emptyList(), files));
            equal(Collections.singletonList("bye"), files.events);
            files.failBye = true;
            fails(IOException.class, () -> BleProtocol.receiveAll(Collections.emptyList(), files));
        });
        System.out.println("PASS: " + passed + " BLE regression tests");
    }

    private static void wakes(BleSessionIo io, Checked wait, boolean cancel) throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1);
        Thread waiter = new Thread(() -> {
            started.countDown();
            try { wait.run(); failure.set(new AssertionError("wait returned normally")); }
            catch (Throwable e) { failure.set(e); }
        }, "ble-test-waiter");
        waiter.setDaemon(true);
        waiter.start();
        check(started.await(1, TimeUnit.SECONDS), "waiter not started");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (waiter.getState() != Thread.State.TIMED_WAITING && waiter.isAlive() && System.nanoTime() < deadline)
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        check(waiter.getState() == Thread.State.TIMED_WAITING, "waiter never entered the blocking wait");
        if (cancel) io.cancel(); else io.fail(new IOException("disconnected"));
        waiter.join(1000);
        check(!waiter.isAlive(), "waiter did not wake promptly");
        Class<?> expected = cancel ? InterruptedException.class : IOException.class;
        check(expected.isInstance(failure.get()), "wrong wait failure: " + failure.get());
    }

    private static byte[] packet(long offset, byte[] body) {
        byte[] packet = new byte[body.length + 4];
        for (int i = 0; i < 4; i++) packet[i] = (byte) (offset >>> (8 * i));
        System.arraycopy(body, 0, packet, 4, body.length);
        return packet;
    }

    private static long crc(byte[] bytes) {
        CRC32 crc = new CRC32();
        crc.update(bytes);
        return crc.getValue();
    }

    private static final class FakeFiles implements BleProtocol.Files<String> {
        final Set<String> durable = new HashSet<>();
        final List<String> events = new ArrayList<>();
        String failFetch;
        boolean skipCommit, failAck, failBye, cancel, cancelAfterCommit;
        public boolean have(String file) throws Exception {
            if (cancel) throw new InterruptedException("cancelled");
            return durable.contains(file);
        }
        public void fetch(String file) throws Exception {
            if (file.equals(failFetch)) throw new IOException("CRC or commit failed");
            if (skipCommit) return;
            durable.add(file);
            events.add("commit " + file);
            events.add("schedule " + file);
            if (cancelAfterCommit) cancel = true;
        }
        public void acknowledge(String file) throws Exception {
            check(durable.contains(file), "acknowledged non-durable file");
            if (failAck) throw new IOException("ACK failed");
            events.add("ack " + file);
        }
        public void finish() throws Exception {
            if (failBye) throw new IOException("BYE failed");
            events.add("bye");
        }
    }

    private static void test(String name, Checked test) throws Exception {
        try { test.run(); passed++; }
        catch (Throwable failure) { throw new AssertionError(name, failure); }
    }

    private static void fails(Class<? extends Exception> expected, Checked action) throws Exception {
        try { action.run(); }
        catch (Exception e) {
            if (expected.isInstance(e)) return;
            throw new AssertionError("Expected " + expected.getSimpleName() + ", got " + e, e);
        }
        throw new AssertionError("Expected " + expected.getSimpleName());
    }

    private static void equal(Object expected, Object actual) {
        check(expected.equals(actual), "Expected " + expected + ", got " + actual);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
