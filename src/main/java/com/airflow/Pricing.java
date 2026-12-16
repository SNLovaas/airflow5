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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Turns an item name from chat into a coin value.
 * Bazaar items use the Sell Offer price, everything else uses the Auction House lowest BIN.
 */
public final class Pricing {
    private static final URI ITEMS_URL = URI.create("https://api.hypixel.net/v2/resources/skyblock/items");

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private volatile Map<String, List<String>> idsByName = Map.of();
    private volatile Map<String, Double> binsByName = Map.of();
    private volatile Map<String, Double> binsById = Map.of();
    private volatile Map<String, String> namesById = Map.of();
    private volatile int binVersion = 0;
    private volatile boolean loadingItems = false, loadingBins = false;

    public volatile String itemsStatus = "Item names not loaded yet";
    public volatile String binStatus = "Lowest BIN not loaded yet";

    public boolean itemsLoaded() { return !idsByName.isEmpty(); }

    /** Counts up every time new lowest BIN prices arrive. */
    public int binVersion() { return binVersion; }

    /** Lowest BIN of an item id, or -1. */
    public double binPrice(String id) {
        Double b = binsById.get(id);
        return b == null ? -1 : b;
    }

    /** Display name for an item id (falls back to a prettified id). */
    public String nameOf(String id) {
        String n = namesById.get(id);
        if (n != null) return n;
        StringBuilder b = new StringBuilder();
        for (String w : id.replace(';', '_').split("_"))
            if (!w.isEmpty()) b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1).toLowerCase()).append(' ');
        return b.toString().trim();
    }

    /** Lowercase, no colour codes, only letters/digits/spaces, so chat names match API names. */
    static String norm(String s) {
        if (s == null) return "";
        s = s.replaceAll("§.", "").toLowerCase(Locale.ROOT);
        s = s.replaceAll("\\[lvl \\d+\\]\\s*", "");
        s = s.replaceAll("[^a-z0-9' ]", " ").replaceAll("\\s+", " ").trim();
        return s;
    }

    /** The Bazaar product id for an item name as shown in game, or null if unknown. */
    public String bazaarId(String name, Map<String, Bazaar.Price> prices) {
        String key = norm(name);
        List<String> ids = idsByName.get(key);
        if (ids != null) for (String id : ids) if (prices.containsKey(id)) return id;
        String guess = key.toUpperCase(Locale.ROOT).replace("'", "").trim().replace(' ', '_');
        if (prices.containsKey(guess)) return guess;
        if (key.endsWith(" shard")) {
            String g2 = "SHARD_" + key.substring(0, key.length() - 6).toUpperCase(Locale.ROOT).replace(' ', '_');
            if (prices.containsKey(g2)) return g2;
        }
        return null;
    }

    /** Price of one item, or -1 if it can't be priced. */
    public double unitPrice(String name, Bazaar bazaar) {
        String key = norm(name);
        List<String> ids = idsByName.get(key);
        if (ids != null) {
            for (String id : ids) {
                Bazaar.Price p = bazaar.prices().get(id);
                if (p != null) return p.sellOffer();
            }
            for (String id : ids) {
                Double b = binsById.get(id);
                if (b != null) return b;
            }
        }
        Double bin = binsByName.get(key);
        return bin == null ? -1 : bin;
    }

    private CompletableFuture<String> get(String url) {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
                .header("User-Agent", "Airflow-Mod").GET().build();
        return http.sendAsync(req, HttpResponse.BodyHandlers.ofString()).thenApply(r -> {
            if (r.statusCode() != 200) throw new IllegalStateException("HTTP " + r.statusCode());
            return r.body();
        });
    }

    /** Item id <-> name list from Hypixel (no key needed). */
    public void refreshItems() {
        if (loadingItems) return;
        loadingItems = true;
        itemsStatus = "Loading item names...";
        get(ITEMS_URL.toString()).handle((body, err) -> {
            try {
                if (err != null) throw new IllegalStateException(rootMessage(err));
                JsonObject root = JsonParser.parseString(body).getAsJsonObject();
                JsonArray arr = root.getAsJsonArray("items");
                Map<String, List<String>> out = new HashMap<>();
                Map<String, String> names = new HashMap<>();
                for (JsonElement e : arr) {
                    JsonObject o = e.getAsJsonObject();
                    if (!o.has("id") || !o.has("name")) continue;
                    names.put(o.get("id").getAsString(), o.get("name").getAsString().replaceAll("§.", ""));
                    out.computeIfAbsent(norm(o.get("name").getAsString()), k -> new ArrayList<>())
                            .add(o.get("id").getAsString());
                }
                idsByName = out;
                namesById = names;
                itemsStatus = "Item names loaded (" + out.size() + ")";
            } catch (Exception ex) {
                itemsStatus = "Item names failed: " + ex.getMessage();
            } finally { loadingItems = false; }
            return null;
        });
    }

    /** Lowest BIN feed: a flat {itemId: price} map (also accepts {"data":{"lowestBins":{...}}}). */
    public void refreshBins(String url) {
        if (loadingBins || url == null || url.isBlank()) return;
        loadingBins = true;
        binStatus = "Loading lowest BIN...";
        get(url).handle((body, err) -> {
            try {
                if (err != null) throw new IllegalStateException(rootMessage(err));
                JsonObject root = JsonParser.parseString(body).getAsJsonObject();
                JsonObject map = root;
                if (root.has("data") && root.get("data").isJsonObject()) {
                    JsonObject d = root.getAsJsonObject("data");
                    map = d.has("lowestBins") && d.get("lowestBins").isJsonObject() ? d.getAsJsonObject("lowestBins") : d;
                }
                Map<String, Double> byName = new HashMap<>(), byId = new HashMap<>();
                for (Map.Entry<String, JsonElement> e : map.entrySet()) {
                    JsonElement v = e.getValue();
                    if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()) {
                        byId.merge(e.getKey(), v.getAsDouble(), Math::min);
                        byName.merge(norm(e.getKey()), v.getAsDouble(), Math::min);
                    }
                }
                if (byId.isEmpty()) throw new IllegalStateException("no prices in response");
                binsById = byId;
                binsByName = byName;
                binVersion++;
                binStatus = "Lowest BIN loaded (" + byId.size() + ")";
            } catch (Exception ex) {
                binStatus = "Lowest BIN failed: " + ex.getMessage();
            } finally { loadingBins = false; }
            return null;
        });
    }

    private static String rootMessage(Throwable t) {
        while (t.getCause() != null) t = t.getCause();
        return String.valueOf(t.getMessage());
    }
}
