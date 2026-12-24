package com.kungurai.sync;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Pure validation for the KungurAI BLE wire protocol (docs/protocol.md, section 4). */
final class BleProtocol {
    static final int MAX_FILES = 2048; // safety cap for BLE LIST response
    static final long MAX_FILE_BYTES = Integer.MAX_VALUE; // firmware's signed 32-bit long

    private BleProtocol() { }

    static String name(String name) throws IOException {
        if (name == null || name.length() < 5 || name.length() >= 64
                || !name.endsWith(".wav") || name.contains("..")
                || !name.matches("[A-Za-z0-9_-][A-Za-z0-9_.-]*\\.wav"))
            throw new IOException("BLE: недопустимое имя записи");
        return name;
    }

    static String format(String format) throws IOException {
        if (!"ogg".equals(format) && !"wav".equals(format))
            throw new IOException("BLE: неизвестный формат записи");
        return format;
    }

    static long size(long size) throws IOException {
        if (size < 0 || size > MAX_FILE_BYTES)
            throw new IOException("BLE: недопустимый размер записи");
        return size;
    }

    static boolean validMeetingId(String mid) {
        return mid != null && mid.matches("[A-Za-z0-9_-]{1,63}");
    }

    static String timeCommand(int capability, long epochMillis) {
        long epoch = epochMillis / 1000;
        if (capability < 1 || epoch < 1704067200L || epoch > 4102444799L) return null;
        return "TIME " + epoch;
    }

    static byte[] command(String command) throws IOException {
        if (command == null) throw new IOException("BLE: недопустимая команда");
        // Firmware uses a 128-byte command buffer; never pass through arbitrary device text.
        String[] fields = command.split(" ", -1);
        if (fields.length == 1) {
            if (!command.equals("HELLO") && !command.equals("LIST") && !command.equals("BYE"))
                throw new IOException("BLE: неизвестная команда");
        } else if (fields.length == 2 && fields[0].equals("ACK")) {
            name(fields[1]);
        } else if (fields.length == 2 && fields[0].equals("TIME")) {
            if (!fields[1].matches("[0-9]{10}") || Long.parseLong(fields[1]) < 1704067200L
                    || Long.parseLong(fields[1]) > 4102444799L)
                throw new IOException("TIME: недопустимое время телефона");
        } else if (fields.length == 3 && fields[0].equals("CLOUD")) {
            name(fields[1]);
            if (!fields[2].matches("2[0-9]{2}")) throw new IOException("CLOUD: неверный код сервера");
        } else if (fields.length == 3 && fields[0].equals("GET")) {
            name(fields[1]);
            if (!fields[2].matches("[0-9]{1,10}")) throw new IOException("GET: неверное смещение");
            size(Long.parseLong(fields[2]));
        } else {
            throw new IOException("BLE: недопустимая команда");
        }
        byte[] bytes = command.getBytes(StandardCharsets.UTF_8);
        if (bytes.length >= 128) throw new IOException("BLE: команда слишком длинная");
        return bytes;
    }

    static void sameName(String expected, String actual) throws IOException {
        if (!expected.equals(name(actual))) throw new IOException("BLE: ответ относится к другой записи");
    }

    static final class Transfer {
        final String name;
        final long size;
        private long next;
        private Long crc;

        Transfer(String name, long size, long offset) throws IOException {
            this.name = BleProtocol.name(name);
            this.size = BleProtocol.size(size);
            if (offset < 0 || offset > size) throw new IOException("GET: неверное смещение докачки");
            this.next = offset;
        }

        long received() { return next; }

        /** Only contiguous bytes may grow a resumable file; a gap must never become a sparse file. */
        void packet(byte[] packet) throws IOException {
            if (packet == null || packet.length <= 4 || packet.length > BleSessionIo.MAX_NOTIFICATION_BYTES)
                throw new IOException("GET: неверный пакет файла");
            long offset = (packet[0] & 255L) | (packet[1] & 255L) << 8
                    | (packet[2] & 255L) << 16 | (packet[3] & 255L) << 24;
            if (offset != next) throw new IOException("GET: пропуск или повтор данных; повторите передачу");
            long end = offset + packet.length - 4;
            if (end > size) throw new IOException("GET: данные выходят за размер записи");
            next = end;
        }

        void eof(String name, long size, String crc) throws IOException {
            sameName(this.name, name);
            if (this.crc != null) throw new IOException("GET: повторный конец файла");
            if (this.size != BleProtocol.size(size)) throw new IOException("GET: размер записи изменился");
            if (crc == null || !crc.matches("[0-9a-fA-F]{8}"))
                throw new IOException("GET: неверная контрольная сумма в ответе");
            this.crc = Long.parseLong(crc, 16);
        }

        // CTRL and DATA use different characteristics: an early EOF is not completion.
        boolean complete() { return crc != null && next == size; }

        void verify(long actualSize, long actualCrc) throws IOException {
            if (!complete() || actualSize != size || actualCrc != crc)
                throw new IOException("GET: контрольная сумма или размер не сошлись; запись будет принята заново");
        }
    }

    interface Files<T> {
        boolean have(T file) throws Exception;
        void fetch(T file) throws Exception;
        void acknowledge(T file) throws Exception;
        void finish() throws Exception;
    }

    /** ACK requires a durable receipt; any fetch/ACK failure prevents successful BYE. */
    static <T> int receiveAll(List<T> files, Files<T> actions) throws Exception {
        int received = 0;
        for (T file : files) {
            if (!actions.have(file)) {
                actions.fetch(file);
                if (!actions.have(file)) throw new IOException("Запись не сохранена; подтверждение не отправлено");
            }
            actions.acknowledge(file);
            received++;
        }
        actions.finish();
        return received;
    }
}
