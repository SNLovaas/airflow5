package com.airflow;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reminds you in chat when your Bazaar Sell Offer is undercut or your Buy Order is overcut.
 * Hypixel's public API does not list a player's own orders, so the mod learns them two ways:
 *  - every time you open "Your Bazaar Orders" it reads all orders (price per unit, amount) from the menu;
 *  - new orders are picked up from the "[Bazaar] ... Setup!" chat line.
 * Each Bazaar refresh it compares your price with the best price on the market.
 *
 * Placing an order replaces what was logged for that item and side, and claimed, filled or cancelled orders
 * are dropped, so an old entry can never "get undercut" by your own newer order.
 */
public final class OrderWatch {
    /** Prices closer than this count as equal (Bazaar prices move in steps of 0.1). */
    private static final double TOLERANCE = 0.05;
    /** After placing an order, wait this long before alerting, so the (cached) Bazaar data can catch up. */
    private static final long GRACE_MS = 60_000L;
    /** The order must be outbid on this many Bazaar refreshes in a row before you get a message. */
    private static final int CONFIRMATIONS = 2;

    private static final Pattern NAME = Pattern.compile("^(BUY|SELL)\\s+(.+)$");
    private static final Pattern PRICE = Pattern.compile("Price per unit:\\s*([\\d,.]+)\\s*coins?");
    private static final Pattern AMOUNT = Pattern.compile("(?:Order|Offer) amount:\\s*([\\d,]+)x");
    private static final Pattern SETUP = Pattern.compile("\\[Bazaar\\] (Buy Order|Sell Offer) Setup! ([\\d,]+)x (.+) for ([\\d,.]+) coins");
    private static final Pattern FILLED = Pattern.compile("\\[Bazaar\\] Your (Buy Order|Sell Offer) for ([\\d,]+)x (.+?) was filled");
    private static final Pattern CLAIM_BUY = Pattern.compile("\\[Bazaar\\] Claimed ([\\d,]+)x (.+?) worth ");
    private static final Pattern CLAIM_SELL = Pattern.compile("\\[Bazaar\\] Claimed [\\d,.]+ coins from selling ([\\d,]+)x (.+?) at ");
    private static final Pattern CANCEL_SELL = Pattern.compile("\\[Bazaar\\] Cancelled! Refunded ([\\d,]+)x (.+?) from cancelling Sell Offer");
    private static final Pattern CANCEL_BUY = Pattern.compile("\\[Bazaar\\] Cancelled! Refunded ([\\d,.]+) coins from cancelling Buy Order");

    /** One of your open orders and how it compares with the market right now. */
    public static final class Tracked {
        public final boolean buy;
        public final String name;
        public final double price;
        public final long amount;
        volatile long remaining;            // not yet claimed
        volatile long placedAt;             // when you placed it (0 = learned from the menu, long ago)
        volatile int streak;                // consecutive Bazaar refreshes where it was outbid
        public volatile String id;          // Bazaar product id, once known
        public volatile double best = -1;   // best competing price: highest buy order / lowest sell offer
        public volatile boolean outbid;     // outbid on enough refreshes in a row to count
        public volatile boolean checked;    // compared with the market at least once
        Tracked(boolean buy, String name, double price, long amount, long placedAt) {
            this.buy = buy; this.name = name; this.price = snap(price); this.amount = amount; this.remaining = amount; this.placedAt = placedAt;
        }
        public boolean known() { return best > 0; }
        /** The price to relist at to be on top again (0.1 better than the best competitor). */
        public double suggested() { return buy ? best + 0.1 : Math.max(0.1, best - 0.1); }
        String key() { return (buy ? "B|" : "S|") + name.toLowerCase(Locale.ROOT) + "|" + String.format(Locale.ROOT, "%.1f", price); }
        boolean is(boolean buy, String name) { return this.buy == buy && this.name.equalsIgnoreCase(name.trim()); }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = Config.DIR.resolve("orders.json");
    /** What is written to orders.json so your orders are remembered after a restart. */
    private record Saved(boolean buy, String name, double price, long amount, long remaining, long placedAt) { }

    private final List<Tracked> orders = new CopyOnWriteArrayList<>();
    private final Map<String, Long> lastAlert = new HashMap<>();
    public volatile String status = "Open Bazaar > Manage Orders once so Airflow can learn your orders.";
    /** For tests: when non-zero, used instead of the system clock. */
    long fakeNow = 0;

    public OrderWatch() { load(); }

    private void load() {
        try {
            if (!Files.exists(FILE)) return;
            List<Saved> list = GSON.fromJson(Files.readString(FILE), new TypeToken<List<Saved>>() { }.getType());
            if (list == null) return;
            for (Saved s : list) {
                Tracked t = new Tracked(s.buy(), s.name(), s.price(), s.amount(), s.placedAt());
                t.remaining = s.remaining();
                orders.add(t);
            }
            if (!orders.isEmpty()) status = "Remembered " + orders.size() + " order" + (orders.size() == 1 ? "" : "s")
                    + " from last time. Open Manage Orders to refresh them.";
        } catch (Exception e) { AirflowClient.LOGGER.warn("Could not read orders.json", e); }
    }

    private void save() {
        try {
            List<Saved> list = new ArrayList<>();
            for (Tracked t : orders) list.add(new Saved(t.buy, t.name, t.price, t.amount, t.remaining, t.placedAt));
            Files.createDirectories(Config.DIR);
            Files.writeString(FILE, GSON.toJson(list));
        } catch (Exception e) { AirflowClient.LOGGER.warn("Could not save orders.json", e); }
    }

    /** Sends a sample reminder so you can see that chat alerts work. */
    public void testAlert() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.player != null) mc.player.sendSystemMessage(Component.literal(
                "§6[Airflow] §c" + "Sell Offer undercut! §fTest Shard §7(yours §e5,000.0§7, best §e4,999.9§7) §8| §7relist at §a4,999.8 §8(this is a test)"));
    }

    public List<Tracked> orders() { return orders; }
    public int count() { return orders.size(); }
    private long now() { return fakeNow > 0 ? fakeNow : System.currentTimeMillis(); }

    /** Bazaar prices come in steps of 0.1; this removes rounding noise from chat totals. */
    static double snap(double p) { return Math.round(p * 10.0) / 10.0; }

    // ============================================================ learning orders
    /** Called every tick while a chest-style menu is open. Reads "Your Bazaar Orders". */
    public void scan(AbstractContainerScreen<?> screen) {
        String title = screen.getTitle().getString();
        if (!title.contains("Bazaar Orders") || title.startsWith("Co-op")) return;
        if (!(screen.getMenu() instanceof ChestMenu menu)) return;
        List<Tracked> found = new ArrayList<>();
        int slots = menu.getRowCount() * 9;
        for (int i = 0; i < slots; i++) {
            ItemStack stack = menu.getSlot(i).getItem();
            if (stack.isEmpty()) continue;
            Matcher nm = NAME.matcher(stack.getHoverName().getString().trim());
            if (!nm.find()) continue;
            double price = -1;
            long amount = 0;
            boolean done = false;
            for (Component line : stack.getOrDefault(DataComponents.LORE, ItemLore.EMPTY).styledLines()) {
                String s = line.getString().trim();
                Matcher pm = PRICE.matcher(s);
                if (pm.find()) price = num(pm.group(1));
                Matcher am = AMOUNT.matcher(s);
                if (am.find()) amount = (long) num(am.group(1));
                if (s.startsWith("Filled:") && s.contains("100%")) done = true;   // completely filled: nothing to watch
                if (s.contains("Click to claim")) done = true;
            }
            if (done || price <= 0) continue;
            Tracked t = new Tracked(nm.group(1).equals("BUY"), nm.group(2).trim(), price, amount, 0);
            for (Tracked old : orders) {            // keep the timing of orders we already knew
                if (old.key().equals(t.key())) { t.placedAt = old.placedAt; t.streak = old.streak; t.id = old.id; break; }
            }
            found.add(t);
        }
        boolean changed = found.size() != orders.size();
        if (!changed) for (int i = 0; i < found.size(); i++) if (!found.get(i).key().equals(orders.get(i).key())) { changed = true; break; }
        orders.clear();
        orders.addAll(found);
        if (changed) save();
        status = "Learned " + found.size() + " order" + (found.size() == 1 ? "" : "s") + " from the Bazaar menu.";
    }

    /** Called for every chat line. Logs new orders, and drops filled, claimed and cancelled ones. */
    public void onChat(String msg) {
        if (!msg.startsWith("[Bazaar]")) return;
        handleChat(msg);
        save();
    }

    private void handleChat(String msg) {
        Matcher m = SETUP.matcher(msg);
        if (m.find()) {
            boolean buy = m.group(1).startsWith("Buy");
            String name = m.group(3).trim();
            long qty = (long) num(m.group(2));
            double total = num(m.group(4));
            if (qty <= 0 || total <= 0) return;
            // Placing an order refreshes the logged price: whatever was logged for this item and side is replaced.
            for (Tracked t : orders) if (t.is(buy, name)) { orders.remove(t); lastAlert.remove(t.key()); }
            orders.add(new Tracked(buy, name, total / qty, qty, now()));
            return;
        }
        m = FILLED.matcher(msg);
        if (m.find()) { removeAll(m.group(1).startsWith("Buy"), m.group(3)); return; }
        m = CLAIM_BUY.matcher(msg);
        if (m.find()) { claim(true, m.group(2), (long) num(m.group(1))); return; }
        m = CLAIM_SELL.matcher(msg);
        if (m.find()) { claim(false, m.group(2), (long) num(m.group(1))); return; }
        m = CANCEL_SELL.matcher(msg);
        if (m.find()) { removeAll(false, m.group(2)); return; }
        m = CANCEL_BUY.matcher(msg);
        if (m.find()) { cancelBuyByRefund(num(m.group(1))); return; }
        if (AirflowClient.config != null && AirflowClient.config.debugChatLog) AirflowClient.LOGGER.info("[Airflow] unhandled Bazaar line: {}", msg);
    }

    private void removeAll(boolean buy, String name) {
        for (Tracked t : orders) if (t.is(buy, name)) { orders.remove(t); lastAlert.remove(t.key()); }
    }

    /** You claimed items or coins for part (or all) of an order. A fully claimed order is gone. */
    private void claim(boolean buy, String name, long qty) {
        for (Tracked t : orders) {
            if (!t.is(buy, name)) continue;
            t.remaining -= qty;
            if (t.remaining <= 0) { orders.remove(t); lastAlert.remove(t.key()); }
            return;
        }
    }

    /** "Cancelled! Refunded X coins from cancelling Buy Order!" names no item, so match it by the coins returned. */
    private void cancelBuyByRefund(double refund) {
        Tracked best = null;
        double bestDiff = Double.MAX_VALUE;
        for (Tracked t : orders) {
            if (!t.buy) continue;
            double diff = Math.abs(t.price * t.remaining - refund);
            if (refund <= t.price * t.remaining * 1.02 + 1 && diff < bestDiff) { bestDiff = diff; best = t; }
        }
        if (best != null) { orders.remove(best); lastAlert.remove(best.key()); }
    }

    // ============================================================ watching the market
    /** Compares every order with the market. Call after each Bazaar refresh, from the client thread. */
    public void check(Map<String, Bazaar.Price> prices, Pricing pricing, Config cfg) {
        long now = now();
        for (Tracked t : orders) {
            if (t.id == null) t.id = pricing.bazaarId(t.name, prices);
            Bazaar.Price p = t.id == null ? null : prices.get(t.id);
            t.checked = true;
            if (p == null) continue;
            t.best = snap(t.buy ? p.instaSell() : p.instaBuy());
            boolean out = t.buy ? t.best > t.price + TOLERANCE : t.best < t.price - TOLERANCE;
            String key = t.key();
            if (cfg.debugChatLog) AirflowClient.LOGGER.info("[Airflow] order {} {} mine={} best={} outbid={}", t.buy ? "BUY" : "SELL", t.name, t.price, t.best, out);
            if (!out) { t.streak = 0; t.outbid = false; lastAlert.remove(key); continue; }
            t.streak++;
            // Just placed, or only seen once: the Bazaar data may be a few seconds behind, so wait.
            if (t.streak < CONFIRMATIONS || (t.placedAt > 0 && now - t.placedAt < GRACE_MS)) { t.outbid = false; continue; }
            t.outbid = true;
            if (!cfg.orderAlerts) continue;
            Long last = lastAlert.get(key);
            boolean due = last == null || (cfg.orderAlertRepeatMin > 0 && now - last >= cfg.orderAlertRepeatMin * 60_000L);
            if (!due) continue;
            lastAlert.put(key, now);
            alert(t);
        }
    }

    private void alert(Tracked t) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) return;
        String what = t.buy ? "Buy Order overcut" : "Sell Offer undercut";
        mc.player.sendSystemMessage(Component.literal("§6[Airflow] §c" + what + "! §f" + t.name
                + " §7(yours §e" + fmt(t.price) + "§7, best §e" + fmt(t.best) + "§7) §8| §7relist at §a" + fmt(t.suggested())));
    }

    private static String fmt(double v) { return String.format(Locale.ROOT, "%,.1f", v); }

    private static double num(String s) {
        try { return Double.parseDouble(s.replace(",", "")); } catch (NumberFormatException e) { return -1; }
    }
}
