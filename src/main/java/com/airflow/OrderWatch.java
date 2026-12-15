package com.airflow;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;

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
 */
public final class OrderWatch {
    /** Prices closer than this count as equal (Bazaar prices move in steps of 0.1). */
    private static final double TOLERANCE = 0.05;

    private static final Pattern NAME = Pattern.compile("^(BUY|SELL)\\s+(.+)$");
    private static final Pattern PRICE = Pattern.compile("Price per unit:\\s*([\\d,.]+)\\s*coins?");
    private static final Pattern AMOUNT = Pattern.compile("(?:Order|Offer) amount:\\s*([\\d,]+)x");
    private static final Pattern SETUP = Pattern.compile("\\[Bazaar\\] (Buy Order|Sell Offer) Setup! ([\\d,]+)x (.+) for ([\\d,.]+) coins\\.?");
    private static final Pattern FILLED = Pattern.compile("\\[Bazaar\\] Your (Buy Order|Sell Offer) for ([\\d,]+)x (.+?) was filled!?");

    /** One of your open orders and how it compares with the market right now. */
    public static final class Tracked {
        public final boolean buy;
        public final String name;
        public final double price;
        public final long amount;
        public volatile String id;          // Bazaar product id, once known
        public volatile double best = -1;   // best competing price: highest buy order / lowest sell offer
        public volatile boolean outbid;
        Tracked(boolean buy, String name, double price, long amount) { this.buy = buy; this.name = name; this.price = price; this.amount = amount; }
        public boolean known() { return best > 0; }
        /** The price to relist at to be on top again (0.1 better than the best competitor). */
        public double suggested() { return buy ? best + 0.1 : Math.max(0.1, best - 0.1); }
        String key() { return (buy ? "B|" : "S|") + name.toLowerCase(Locale.ROOT) + "|" + String.format(Locale.ROOT, "%.1f", price); }
    }

    private final List<Tracked> orders = new CopyOnWriteArrayList<>();
    private final Map<String, Long> lastAlert = new HashMap<>();
    public volatile String status = "Open Bazaar > Manage Orders once so Airflow can learn your orders.";

    public List<Tracked> orders() { return orders; }
    public int count() { return orders.size(); }

    // ============================================================ learning orders
    /** Called every tick while a chest-style menu is open. Reads "Your Bazaar Orders". */
    public void scan(AbstractContainerScreen<?> screen) {
        String title = screen.getTitle().getString();
        if (!title.equals("Your Bazaar Orders")) return;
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
            found.add(new Tracked(nm.group(1).equals("BUY"), nm.group(2).trim(), price, amount));
        }
        orders.clear();
        orders.addAll(found);
        status = "Learned " + found.size() + " order" + (found.size() == 1 ? "" : "s") + " from the Bazaar menu.";
    }

    /** Called for every chat line. Picks up newly placed orders and fully filled ones. */
    public void onChat(String msg) {
        if (!msg.startsWith("[Bazaar]")) return;
        Matcher m = SETUP.matcher(msg);
        if (m.find()) {
            long qty = (long) num(m.group(2));
            double total = num(m.group(4));
            if (qty > 0 && total > 0) orders.add(new Tracked(m.group(1).startsWith("Buy"), m.group(3).trim(), total / qty, qty));
            return;
        }
        m = FILLED.matcher(msg);
        if (m.find()) {
            boolean buy = m.group(1).startsWith("Buy");
            String name = m.group(3).trim();
            for (Tracked t : orders) if (t.buy == buy && t.name.equalsIgnoreCase(name)) { orders.remove(t); break; }
        }
    }

    // ============================================================ watching the market
    /** Compares every order with the market. Call after each Bazaar refresh, from the client thread. */
    public void check(Map<String, Bazaar.Price> prices, Pricing pricing, Config cfg) {
        long now = System.currentTimeMillis();
        for (Tracked t : orders) {
            if (t.id == null) t.id = pricing.bazaarId(t.name, prices);
            Bazaar.Price p = t.id == null ? null : prices.get(t.id);
            if (p == null) continue;
            t.best = t.buy ? p.instaSell() : p.instaBuy();
            t.outbid = t.buy ? t.best > t.price + TOLERANCE : t.best < t.price - TOLERANCE;
            String key = t.key();
            if (!t.outbid) { lastAlert.remove(key); continue; }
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
