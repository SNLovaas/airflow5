package com.airflow;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Reads the public Hypixel Bazaar endpoint (no API key needed): prices and weekly trade volume. */
public final class Bazaar {
    private static final double HOURS_PER_WEEK = 7 * 24;

    /**
     * instaBuy  = what you pay to buy instantly (lowest sell offer).
     * instaSell = what you get when selling instantly (highest buy order).
     * buyMovingWeek / sellMovingWeek = how many items were instantly bought / sold in the last week.
     * sellOfferTop / buyOrderTop = how many items are queued at the best sell offer / best buy order price
     * (a new order waits behind those before it fills).
     */
    public record Price(double instaBuy, double instaSell, double buyMovingWeek, double sellMovingWeek,
                        double sellOfferTop, double buyOrderTop,
                        double[] offerP, double[] offerA, double[] orderP, double[] orderA) {
        public Price(double instaBuy, double instaSell, double buyMovingWeek, double sellMovingWeek) {
            this(instaBuy, instaSell, buyMovingWeek, sellMovingWeek, 0, 0, null, null, null, null);
        }
        public Price(double instaBuy, double instaSell, double buyMovingWeek, double sellMovingWeek, double sellOfferTop, double buyOrderTop) {
            this(instaBuy, instaSell, buyMovingWeek, sellMovingWeek, sellOfferTop, buyOrderTop, null, null, null, null);
        }
        /** Cost of insta buying qty items by walking up the sell offers. thin = the listed offers run out. */
        public double walkBuy(double qty) { return walk(offerP, offerA, qty, instaBuy); }
        /** Coins (before tax) from insta selling qty items by walking down the buy orders. */
        public double walkSell(double qty) { return walk(orderP, orderA, qty, instaSell); }
        public boolean buyThin(double qty) { return thin(offerA, qty); }
        public boolean sellThin(double qty) { return thin(orderA, qty); }
        private static boolean thin(double[] a, double qty) {
            if (a == null) return false;
            double s = 0; for (double v : a) s += v;
            return qty > s;
        }
        private static double walk(double[] p, double[] a, double qty, double flat) {
            if (p == null || a == null || p.length == 0) return qty * flat;
            double left = qty, cost = 0;
            for (int i = 0; i < p.length && left > 0; i++) { double t = Math.min(left, a[i]); cost += t * p[i]; left -= t; }
            if (left > 0) cost += left * p[p.length - 1];   // beyond the listed depth: last price (real price is worse)
            return cost;
        }
        /** Cost when placing a buy order: just above the best existing buy order. */
        public double buyOrder() { return instaSell + 0.1; }
        /** Revenue when placing a sell offer: just below the best existing sell offer. */
        public double sellOffer() { return Math.max(0, instaBuy - 0.1); }
        /** Items per hour that players buy instantly (same measure SkyShards uses). */
        public double instantBuyPerHour() { return buyMovingWeek / HOURS_PER_WEEK; }
        /** Items per hour that players sell instantly. */
        public double instantSellPerHour() { return sellMovingWeek / HOURS_PER_WEEK; }
    }

    private static final URI URL = URI.create("https://api.hypixel.net/v2/skyblock/bazaar");
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private volatile Map<String, Price> prices = Map.of();
    private volatile long lastUpdate = 0;
    private volatile boolean loading = false;
    public volatile String status = "Bazaar not loaded yet";

    public Map<String, Price> prices() { return prices; }
    public long lastUpdate() { return lastUpdate; }

    public void refresh() {
        if (loading) return;
        loading = true;
        status = "Loading Bazaar prices...";
        http.sendAsync(HttpRequest.newBuilder(URL).timeout(Duration.ofSeconds(20)).header("User-Agent", "Airflow-Mod").GET().build(),
                        HttpResponse.BodyHandlers.ofString())
                .thenAccept(resp -> {
                    try {
                        JsonObject root = JsonParser.parseString(resp.body()).getAsJsonObject();
                        if (!root.get("success").getAsBoolean()) throw new IllegalStateException("API said success=false");
                        Map<String, Price> out = new ConcurrentHashMap<>();
                        for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("products").entrySet()) {
                            JsonObject p = e.getValue().getAsJsonObject();
                            // buy_summary = sell offers (what you pay on Insta Buy)
                            // sell_summary = buy orders (what you get on Insta Sell)
                            double buy = top(p.getAsJsonArray("buy_summary"));
                            double sell = top(p.getAsJsonArray("sell_summary"));
                            double buyWeek = 0, sellWeek = 0;
                            if (p.has("quick_status") && p.get("quick_status").isJsonObject()) {
                                JsonObject q = p.getAsJsonObject("quick_status");
                                buyWeek = num(q, "buyMovingWeek");
                                sellWeek = num(q, "sellMovingWeek");
                            }
                            if (buy > 0 && sell > 0) out.put(e.getKey(), new Price(buy, sell, buyWeek, sellWeek,
                                    topAmount(p.getAsJsonArray("buy_summary")), topAmount(p.getAsJsonArray("sell_summary")),
                                    levels(p.getAsJsonArray("buy_summary"), "pricePerUnit"), levels(p.getAsJsonArray("buy_summary"), "amount"),
                                    levels(p.getAsJsonArray("sell_summary"), "pricePerUnit"), levels(p.getAsJsonArray("sell_summary"), "amount")));
                        }
                        prices = out;
                        lastUpdate = System.currentTimeMillis();
                        status = "Bazaar: " + out.size() + " items";
                    } catch (Exception ex) {
                        status = "Bazaar update failed: " + ex.getMessage();
                    } finally { loading = false; }
                })
                .exceptionally(ex -> { status = "Bazaar update failed: " + ex.getMessage(); loading = false; return null; });
    }

    private static double num(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsDouble() : 0;
    }

    private static double[] levels(JsonArray a, String key) {
        if (a == null || a.isEmpty()) return null;
        double[] out = new double[a.size()];
        for (int i = 0; i < out.length; i++) out[i] = a.get(i).getAsJsonObject().get(key).getAsDouble();
        return out;
    }

    private static double topAmount(JsonArray a) {
        if (a == null || a.isEmpty()) return 0;
        JsonObject o = a.get(0).getAsJsonObject();
        return o.has("amount") ? o.get("amount").getAsDouble() : 0;
    }

    private static double top(JsonArray a) {
        return (a == null || a.isEmpty()) ? 0 : a.get(0).getAsJsonObject().get("pricePerUnit").getAsDouble();
    }
}
