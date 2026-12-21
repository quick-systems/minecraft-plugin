package dev.xkotelek.quickshop.delivery;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

public final class DeliveryJournal {
    public static final int MAX_ENTRIES = 256;
    public static final int MAX_BYTES = 4 * 1024 * 1024;
    public static final int MAX_PROGRESS_BYTES = 256 * 1024;

    // Interned so every plugin instance in the JVM shares it, including one left over from a reload.
    private static final Object FILE_LOCK = "dev.xkotelek.quickshop.delivery-journal".intern();

    public enum State { PENDING, READY }

    public static final class Entry {
        public final String id;
        public final State state;
        public final String token;
        public final String nickname;
        public final String product;
        public final boolean broadcast;
        public final List<String> commands;
        public final int done;
        // Commands whose dispatch began: written before each command runs, so after a crash
        // started > done means command `done` may or may not have taken effect.
        public final int started;
        public final String shop;
        public Entry(String id, State state, String token, String nickname, String product, boolean broadcast, List<String> commands, int done) {
            this(id, state, token, nickname, product, broadcast, commands, done, null);
        }

        public Entry(String id, State state, String token, String nickname, String product, boolean broadcast, List<String> commands, int done, String shop) {
            this(id, state, token, nickname, product, broadcast, commands, done, shop, done);
        }

        public Entry(String id, State state, String token, String nickname, String product, boolean broadcast, List<String> commands, int done, String shop, int started) {
            this.id = id;
            this.state = state;
            this.token = token;
            this.nickname = nickname;
            this.product = product;
            this.broadcast = broadcast;
            this.commands = Collections.unmodifiableList(new ArrayList<>(commands));
            this.done = Math.max(0, Math.min(done, this.commands.size()));
            this.started = Math.max(this.done, Math.min(started, this.commands.size()));
            this.shop = shop == null || shop.isEmpty() ? null : shop;
        }

        /** Whether any command of this order ran, or may have run before a crash. */
        public boolean begun() {
            return started > 0;
        }

        Entry withState(State next) {
            return new Entry(id, next, token, nickname, product, broadcast, commands, done, shop, started);
        }

        Entry withDone(int next) {
            int value = Math.max(done, next);
            return new Entry(id, state, token, nickname, product, broadcast, commands, value, shop, Math.max(started, value));
        }

        Entry withStarted(int next) {
            return new Entry(id, state, token, nickname, product, broadcast, commands, done, shop, Math.max(started, next));
        }
    }

    private static final int ENVELOPE_BYTES = "{\"orders\":[]}".length();

    public static final class FullException extends IOException {
        public FullException(String message) {
            super(message);
        }
    }

    private interface Change {
        boolean apply(Map<String, Entry> entries) throws IOException;
    }

    private final Path file;
    private final Path temp;
    private final Path lock;
    private final Path progress;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private volatile boolean closed;

    public DeliveryJournal(File file) {
        this.file = file.toPath();
        this.temp = this.file.resolveSibling(file.getName() + ".tmp");
        this.lock = this.file.resolveSibling(file.getName() + ".lock");
        this.progress = this.file.resolveSibling(file.getName() + ".progress");
    }

    public void load() throws IOException {
        synchronized (FILE_LOCK) {
            synchronized (this) {
                Map<String, Entry> read = readDisk();
                entries.clear();
                entries.putAll(read);
            }
        }
    }

    public void close() {
        closed = true;
    }

    public synchronized boolean hasRoom() {
        return entries.size() < MAX_ENTRIES;
    }

    public synchronized boolean contains(String orderId) {
        return entries.containsKey(orderId);
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized Entry get(String orderId) {
        return entries.get(orderId);
    }

    public synchronized List<Entry> entries() {
        return Collections.unmodifiableList(new ArrayList<>(entries.values()));
    }

    public synchronized Map<String, List<String>> snapshot() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Entry entry : entries.values()) out.put(entry.id, entry.commands);
        return Collections.unmodifiableMap(out);
    }

    public void add(String orderId, List<String> commands) throws IOException {
        Entry entry = new Entry(orderId, State.READY, null, null, null, false, commands, 0);
        mutate(map -> {
            if (!map.containsKey(orderId) && map.size() >= MAX_ENTRIES) throw full();
            map.put(orderId, entry);
            return true;
        });
    }

    public Entry addPending(Entry entry) throws IOException {
        mutate(map -> {
            if (map.containsKey(entry.id)) return false;
            if (map.size() >= MAX_ENTRIES) throw full();
            map.put(entry.id, entry.withState(State.PENDING));
            return true;
        });
        return get(entry.id);
    }

    public void markReady(String orderId) throws IOException {
        mutate(map -> {
            Entry entry = map.get(orderId);
            if (entry == null) throw new IOException("order " + orderId + " is not in the delivery journal");
            if (entry.state == State.READY) return false;
            map.put(orderId, entry.withState(State.READY));
            return true;
        });
    }

    public void remove(String orderId) throws IOException {
        mutate(map -> map.remove(orderId) != null);
    }

    public void removeAll(Collection<String> orderIds) throws IOException {
        if (orderIds.isEmpty()) return;
        mutate(map -> {
            boolean changed = false;
            for (String orderId : orderIds) changed |= map.remove(orderId) != null;
            return changed;
        });
    }

    // One appended line per command instead of a full rewrite. The next rewrite folds the lines in.
    public void progress(String orderId, int done) throws IOException {
        append(orderId, String.valueOf(done), entry -> entry.withDone(done));
    }

    // Written before command `count` (1-based) is dispatched. A crash before the matching progress line
    // leaves started > done, so a restart knows that command may already have taken effect.
    public void started(String orderId, int count) throws IOException {
        append(orderId, "+" + count, entry -> entry.withStarted(count));
    }

    private void append(String orderId, String value, UnaryOperator<Entry> update) throws IOException {
        boolean compact;
        synchronized (FILE_LOCK) {
            synchronized (this) {
                if (closed) throw new IOException("delivery journal is closed");
                try (FileChannel channel = openLock();
                     FileLock ignored = channel.lock()) {
                    byte[] line = (orderId + " " + value + "\n").getBytes(StandardCharsets.UTF_8);
                    try (FileChannel out = FileChannel.open(progress, StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE)) {
                        ByteBuffer buffer = ByteBuffer.wrap(line);
                        while (buffer.hasRemaining()) out.write(buffer);
                        compact = out.size() > MAX_PROGRESS_BYTES;
                    }
                    Entry entry = entries.get(orderId);
                    if (entry != null) entries.put(orderId, update.apply(entry));
                }
            }
        }
        if (compact) mutate(map -> true);
    }

    private void mutate(Change change) throws IOException {
        synchronized (FILE_LOCK) {
            synchronized (this) {
                if (closed) throw new IOException("delivery journal is closed");
                try (FileChannel channel = openLock();
                     FileLock ignored = channel.lock()) {
                    Map<String, Entry> map = readDisk();
                    if (change.apply(map)) write(map);
                    entries.clear();
                    entries.putAll(map);
                }
            }
        }
    }

    private FileChannel openLock() throws IOException {
        Path parent = file.getParent();
        if (parent != null) Files.createDirectories(parent);
        return FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
    }

    private static FullException full() {
        return new FullException("the delivery journal is full (" + MAX_ENTRIES + " orders or " + MAX_BYTES + " bytes)");
    }

    private Map<String, Entry> readDisk() throws IOException {
        Map<String, Entry> read = new LinkedHashMap<>();
        if (!Files.isRegularFile(file)) return read;
        if (Files.size(file) > MAX_BYTES) throw new IOException("delivery journal is larger than " + MAX_BYTES + " bytes");
        String text;
        try (InputStream in = Files.newInputStream(file)) {
            text = new String(Http.readCapped(in, MAX_BYTES), StandardCharsets.UTF_8);
        }
        JsonObject root = Json.parseObject(text);
        if (root == null) throw new IOException("delivery journal is not valid JSON");
        JsonElement list = root.get("orders");
        if (list == null || !list.isJsonArray()) return read;
        for (JsonElement element : list.getAsJsonArray()) {
            if (!element.isJsonObject()) continue;
            Entry entry = parse(element.getAsJsonObject());
            if (entry == null) continue;
            if (read.size() >= MAX_ENTRIES && !read.containsKey(entry.id)) {
                throw new IOException("delivery journal has more than " + MAX_ENTRIES + " orders");
            }
            read.put(entry.id, entry);
        }
        applyProgress(read);
        return read;
    }

    private void applyProgress(Map<String, Entry> read) throws IOException {
        if (!Files.isRegularFile(progress)) return;
        String text;
        try (InputStream in = Files.newInputStream(progress)) {
            text = new String(Http.readCapped(in, MAX_BYTES), StandardCharsets.UTF_8);
        }
        try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int space = line.lastIndexOf(' ');
                if (space < 1) continue;
                Entry entry = read.get(line.substring(0, space));
                if (entry == null) continue;
                String value = line.substring(space + 1).trim();
                try {
                    if (value.startsWith("+")) {
                        read.put(entry.id, entry.withStarted(Integer.parseInt(value.substring(1))));
                    } else {
                        read.put(entry.id, entry.withDone(Integer.parseInt(value)));
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
    }

    private static Entry parse(JsonObject item) {
        String id = Json.string(item, "id", null);
        JsonElement commands = item.get("commands");
        if (id == null || commands == null || !commands.isJsonArray()) return null;
        List<String> resolved = new ArrayList<>();
        for (JsonElement command : commands.getAsJsonArray()) {
            if (command.isJsonPrimitive() && command.getAsJsonPrimitive().isString()) resolved.add(command.getAsString());
        }
        State state = "pending".equals(Json.string(item, "state", "ready")) ? State.PENDING : State.READY;
        int done = 0;
        try {
            done = Integer.parseInt(Json.string(item, "done", "0"));
        } catch (NumberFormatException ignored) {
        }
        int started = done;
        try {
            started = Integer.parseInt(Json.string(item, "started", String.valueOf(done)));
        } catch (NumberFormatException ignored) {
        }
        Boolean broadcast = Json.bool(item, "broadcast");
        return new Entry(id, state, Json.string(item, "token", null), Json.string(item, "nickname", null),
                Json.string(item, "product", null), broadcast != null && broadcast, resolved, done, Json.string(item, "shop", null), started);
    }

    public static long bytes(Entry entry) {
        return Json.toJson(serialize(entry)).getBytes(StandardCharsets.UTF_8).length;
    }

    public static long journalBytes(Collection<Long> entryBytes) {
        long total = ENVELOPE_BYTES;
        for (long size : entryBytes) total += size;
        return total + Math.max(0, entryBytes.size() - 1);
    }

    public static boolean fits(Entry entry) {
        return journalBytes(Collections.singletonList(bytes(entry))) <= MAX_BYTES;
    }

    private static JsonObject serialize(Entry entry) {
        JsonObject item = new JsonObject();
        item.addProperty("id", entry.id);
        item.addProperty("state", entry.state == State.PENDING ? "pending" : "ready");
        if (entry.token != null) item.addProperty("token", entry.token);
        if (entry.shop != null) item.addProperty("shop", entry.shop);
        if (entry.nickname != null) item.addProperty("nickname", entry.nickname);
        if (entry.product != null) item.addProperty("product", entry.product);
        item.addProperty("broadcast", entry.broadcast);
        JsonArray commands = new JsonArray();
        for (String command : entry.commands) commands.add(new JsonPrimitive(command));
        item.add("commands", commands);
        item.addProperty("done", entry.done);
        if (entry.started > entry.done) item.addProperty("started", entry.started);
        return item;
    }

    private void write(Map<String, Entry> map) throws IOException {
        if (map.size() > MAX_ENTRIES) throw full();
        JsonArray list = new JsonArray();
        for (Entry entry : map.values()) list.add(serialize(entry));
        JsonObject root = new JsonObject();
        root.add("orders", list);
        byte[] bytes = Json.toJson(root).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw full();

        // Write, fsync and rename, so a crash leaves either the old journal or the new one.
        try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
        try {
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
        Files.deleteIfExists(progress);
    }
}
