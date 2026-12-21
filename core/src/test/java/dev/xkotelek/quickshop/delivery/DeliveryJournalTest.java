package dev.xkotelek.quickshop.delivery;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeliveryJournalTest {
    @TempDir
    Path dir;

    private File file() {
        return dir.resolve("delivery-journal.json").toFile();
    }

    @Test
    void entriesSurviveARestartInOrderAndRemovalIsPersisted() throws IOException {
        DeliveryJournal journal = new DeliveryJournal(file());
        journal.load();
        journal.add("order_a", Arrays.asList("give Steve diamond", "say \"hi\" \\ there"));
        journal.add("order_b", Collections.singletonList("lp user Alex parent add vip"));

        DeliveryJournal reopened = new DeliveryJournal(file());
        reopened.load();
        Map<String, List<String>> entries = reopened.snapshot();
        assertEquals(Arrays.asList("order_a", "order_b"), Arrays.asList(entries.keySet().toArray()));
        assertEquals(Arrays.asList("give Steve diamond", "say \"hi\" \\ there"), entries.get("order_a"));

        reopened.remove("order_a");
        DeliveryJournal again = new DeliveryJournal(file());
        again.load();
        assertEquals(Collections.singleton("order_b"), again.snapshot().keySet());
        assertFalse(Files.exists(dir.resolve("delivery-journal.json.tmp")));
    }

    @Test
    void aMissingFileIsAnEmptyJournal() throws IOException {
        DeliveryJournal journal = new DeliveryJournal(file());
        journal.load();
        assertEquals(0, journal.size());
        journal.remove("order_x");
        assertFalse(file().exists());
    }

    @Test
    void aCorruptFileIsReportedAndNotOverwritten() throws IOException {
        Files.write(file().toPath(), "{\"orders\": [".getBytes(StandardCharsets.UTF_8));
        DeliveryJournal journal = new DeliveryJournal(file());
        assertThrows(IOException.class, journal::load);
        assertEquals("{\"orders\": [", new String(Files.readAllBytes(file().toPath()), StandardCharsets.UTF_8));
    }

    @Test
    void theJournalIsBounded() throws IOException {
        DeliveryJournal journal = new DeliveryJournal(file());
        journal.load();
        for (int i = 0; i < DeliveryJournal.MAX_ENTRIES; i++) {
            assertTrue(journal.hasRoom());
            journal.add("order_" + i, Collections.singletonList("say " + i));
        }
        assertFalse(journal.hasRoom());
    }

    @Test
    void anOversizedFileIsRefused() throws IOException {
        byte[] big = new byte[DeliveryJournal.MAX_BYTES + 1];
        Arrays.fill(big, (byte) ' ');
        Files.write(file().toPath(), big);
        assertThrows(IOException.class, new DeliveryJournal(file())::load);
    }

    @Test
    void theShopAnOrderWasClaimedForSurvivesARestartAndOldEntriesHaveNone() throws IOException {
        DeliveryJournal journal = new DeliveryJournal(file());
        journal.load();
        journal.addPending(new DeliveryJournal.Entry("order_a", DeliveryJournal.State.PENDING, "token-0123456789abcdef", "Steve", "Rank", true,
                Collections.singletonList("give Steve diamond"), 0, "shop_a"));
        journal.markReady("order_a");
        journal.add("order_b", Collections.singletonList("say hi"));

        DeliveryJournal reopened = new DeliveryJournal(file());
        reopened.load();
        assertEquals("shop_a", reopened.get("order_a").shop);
        assertEquals(DeliveryJournal.State.READY, reopened.get("order_a").state);
        assertEquals(null, reopened.get("order_b").shop);
        assertTrue(new String(Files.readAllBytes(file().toPath()), StandardCharsets.UTF_8).contains("\"shop\":\"shop_a\""));
    }

    @Test
    void theSizeOfAnEntryMatchesWhatTheJournalWrites() throws IOException {
        DeliveryJournal journal = new DeliveryJournal(file());
        journal.load();
        DeliveryJournal.Entry a = new DeliveryJournal.Entry("order_a", DeliveryJournal.State.PENDING, "t", "Steve", "Rank <b>", true,
                Arrays.asList("say <hi> \"there\"", "give Steve diamond"), 0, "shop_a");
        DeliveryJournal.Entry b = new DeliveryJournal.Entry("order_b", DeliveryJournal.State.PENDING, "u", "Alex", "Rank", false,
                Collections.singletonList("say é"), 0, null);
        journal.addPending(a);
        journal.addPending(b);
        long expected = DeliveryJournal.journalBytes(Arrays.asList(DeliveryJournal.bytes(a), DeliveryJournal.bytes(b)));
        assertEquals(expected, Files.size(file().toPath()));
    }

    @Test
    void aStartedCommandSurvivesAReopenAndACompaction(@TempDir Path tmp) throws IOException {
        File file = tmp.resolve("started.json").toFile();
        DeliveryJournal journal = new DeliveryJournal(file);
        journal.load();
        journal.add("order_1", Arrays.asList("c1", "c2", "c3"));
        journal.progress("order_1", 1);
        journal.started("order_1", 2);

        DeliveryJournal reopened = new DeliveryJournal(file);
        reopened.load();
        assertEquals(1, reopened.get("order_1").done);
        assertEquals(2, reopened.get("order_1").started);
        assertTrue(reopened.get("order_1").begun());

        // A full rewrite folds the progress lines into the journal and keeps the marker.
        reopened.add("order_2", Arrays.asList("x"));
        DeliveryJournal compacted = new DeliveryJournal(file);
        compacted.load();
        assertEquals(1, compacted.get("order_1").done);
        assertEquals(2, compacted.get("order_1").started);
        assertFalse(compacted.get("order_2").begun());

        compacted.progress("order_1", 2);
        DeliveryJournal finished = new DeliveryJournal(file);
        finished.load();
        assertEquals(2, finished.get("order_1").started);
        assertEquals(2, finished.get("order_1").done);
    }
}
