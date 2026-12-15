package com.airflow;

import com.google.gson.Gson;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * High Class Archfiend Helmet tracker. The helmet gives every drop a 50% chance to be doubled
 * and a 50% chance to be deleted, and says so in chat. We count both and price them.
 */
public final class Tracker {
    public static final class Entry { public long doubledQty, deletedQty; }
    public static final class Data { public Map<String, Entry> items = new LinkedHashMap<>(); }

    public record Row(String name, long qty, double unit, double value) { }
    public record View(List<Row> doubled, List<Row> deleted, double gained, double lost,
                       int hiddenDoubled, int hiddenDeleted) {
        public double profit() { return gained - lost; }
    }

    private static final Gson GSON = new Gson();
    private static final Path FILE = Config.DIR.resolve("tracker.json");
    // Anchored to the start of the line so another player's chat can't fake it.
    private static final Pattern EVENT = Pattern.compile("^(?:JACKPOT|WOMP WOMP)!\\s*You just (DOUBLED|DELETED)\\s+(.+?)!?\\s*$");
    private static final Pattern ARTICLE = Pattern.compile("^(?:an?|the)\\s+", Pattern.CASE_INSENSITIVE);
    private static final Pattern QTY = Pattern.compile("^(\\d[\\d,]*)x\\s+");
    // Dyes: "Tragically, this item was DELETED by their High Class Archfiend Helmet!" and the item name comes next.
    private static final Pattern DYE = Pattern.compile("(?i)(?:Tragically|Miraculously)[,.]?\\s+this item was (DOUBLED|DELETED) by their High Class Archfiend Helmet!?\\s*(.*)$");
    private static final Pattern CHAT_LINE = Pattern.compile("^(?:\\[[^\\]]+\\]\\s*)*\\w{1,16}:\\s|^(?:Party|Guild|Officer|Co-op|From|To)\\b.*");
    private static final long DYE_WAIT_MS = 4000;

    public Data session = new Data();
    public Data total = new Data();
    private final Config cfg;
    private int pendingDye = 0;      // 0 = none, 1 = doubled, 2 = deleted
    private long pendingDyeAt = 0;

    public Tracker(Config cfg) {
        this.cfg = cfg;
        try {
            if (Files.exists(FILE)) {
                Data d = GSON.fromJson(Files.readString(FILE), Data.class);
                if (d != null && d.items != null) total = d;
            }
        } catch (Exception ignored) { }
    }

    public void onChat(String line) {
        if (!cfg.trackerEnabled) return;
        line = line.strip();
        if (cfg.debugChatLog && (line.contains("DOUBLED") || line.contains("DELETED")))
            AirflowClient.LOGGER.info("[tracker-debug] {}", line);
        if (cfg.debugChatLog && pendingDye != 0) AirflowClient.LOGGER.info("[tracker-debug] (after dye message) {}", line);
        if (line.isEmpty()) return;

        // A dye message was just shown, so this line is the item name.
        if (pendingDye != 0) {
            boolean fresh = System.currentTimeMillis() - pendingDyeAt <= DYE_WAIT_MS;
            boolean doubledDye = pendingDye == 1;
            pendingDye = 0;
            if (fresh && !CHAT_LINE.matcher(line).find() && !DYE.matcher(line).find() && !EVENT.matcher(line).find()) {
                recordItem(line, doubledDye);
                return;
            }
        }
        Matcher dye = DYE.matcher(line);
        if (dye.find()) {
            boolean doubledDye = dye.group(1).equalsIgnoreCase("DOUBLED");
            String rest = dye.group(2).strip();
            if (!rest.isEmpty()) recordItem(rest, doubledDye);       // name on the same line
            else { pendingDye = doubledDye ? 1 : 2; pendingDyeAt = System.currentTimeMillis(); }
            return;
        }
        Matcher m = EVENT.matcher(line);
        if (!m.find()) return;
        recordItem(m.group(2), m.group(1).equals("DOUBLED"));
    }

    /** Cleans up "a Foo", "3x Foo" and trailing "!" and adds the item to the session and total. */
    private void recordItem(String rawName, boolean doubled) {
        String name = ARTICLE.matcher(rawName.strip().replaceAll("[!.]+$", "")).replaceFirst("");
        long qty = 1;
        Matcher q = QTY.matcher(name);
        if (q.find()) {
            try { qty = Long.parseLong(q.group(1).replace(",", "")); } catch (NumberFormatException ignored) { }
            name = name.substring(q.end());
        }
        name = name.strip();
        if (name.isEmpty()) return;
        add(session, name, qty, doubled);
        add(total, name, qty, doubled);
        save();
    }

    private static void add(Data d, String name, long qty, boolean doubled) {
        Entry e = d.items.computeIfAbsent(name, k -> new Entry());
        if (doubled) e.doubledQty += qty; else e.deletedQty += qty;
    }

    /** Prices everything and keeps only items worth at least {@code minValue} each. */
    public View view(boolean allTime, Pricing pricing, Bazaar bazaar, long minValue) {
        Data d = allTime ? total : session;
        List<Row> up = new ArrayList<>(), down = new ArrayList<>();
        int hiddenUp = 0, hiddenDown = 0;
        double gained = 0, lost = 0;
        for (Map.Entry<String, Entry> e : d.items.entrySet()) {
            double unit = pricing.unitPrice(e.getKey(), bazaar);
            boolean show = unit >= minValue;
            Entry v = e.getValue();
            if (v.doubledQty > 0) {
                if (show) { double val = unit * v.doubledQty; up.add(new Row(e.getKey(), v.doubledQty, unit, val)); gained += val; }
                else hiddenUp++;
            }
            if (v.deletedQty > 0) {
                if (show) { double val = unit * v.deletedQty; down.add(new Row(e.getKey(), v.deletedQty, unit, val)); lost += val; }
                else hiddenDown++;
            }
        }
        up.sort(Comparator.comparingDouble(Row::value).reversed());     // most profit first
        down.sort(Comparator.comparingDouble(Row::value).reversed());   // most loss first
        return new View(up, down, gained, lost, hiddenUp, hiddenDown);
    }

    public void resetSession() { session = new Data(); }
    public void resetTotal() { total = new Data(); session = new Data(); save(); }

    public void save() {
        try { Files.createDirectories(Config.DIR); Files.writeString(FILE, GSON.toJson(total)); }
        catch (Exception ignored) { }
    }
}
