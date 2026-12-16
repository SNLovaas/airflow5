package com.airflow;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Forge flips. Recipes (inputs, coins, duration) come from the NotEnoughUpdates item repo, which stores one JSON file
 * per item. The mod downloads the files of the known forge items once a day and keeps a copy in config/airflow.
 * Inputs and outputs are priced from the Bazaar. Only recipes whose result sells on the Bazaar are listed (no drills or other Auction House items).
 */
public final class Forge {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CACHE = Config.DIR.resolve("forge-recipes.json");
    private static final String REPO = "https://raw.githubusercontent.com/NotEnoughUpdates/NotEnoughUpdates-REPO/master/items/";

    /** Forge items to look up. Ids that do not exist or have no forge recipe are skipped silently. */
    static final String[] SEED = {
            "REFINED_DIAMOND", "REFINED_MITHRIL", "REFINED_TITANIUM", "REFINED_MINERAL", "REFINED_AMBER", "REFINED_UMBER", "REFINED_TUNGSTEN",
            "FUEL_TANK", "BEJEWELED_HANDLE", "DRILL_ENGINE", "GEMSTONE_MIXTURE", "GLACITE_AMALGAMATION", "GOLDEN_PLATE", "MITHRIL_PLATE",
            "PERFECT_PLATE", "TITANIUM_PLATE", "TUNGSTEN_PLATE", "UMBER_PLATE", "PURE_MITHRIL", "TITANIUM_TESSERACT", "TITANIUM_DRILL_ENGINE",
            "TITANIUM_PLATED_DRILL_ENGINE", "MITHRIL_DRILL_ENGINE", "MITHRIL_DRILL_SX_R226", "MITHRIL_DRILL_SX_R326", "TITANIUM_DRILL_DR_X355",
            "TITANIUM_DRILL_DR_X455", "TITANIUM_DRILL_DR_X555", "TITANIUM_DRILL_DR_X655", "RUBY_DRILL_TX_15", "GEMSTONE_DRILL_LT_522",
            "TOPAZ_DRILL_KGR_12", "AMBER_DRILL", "DIVAN_DRILL", "DIVAN_ALLOY", "DIVAN_FRAGMENT", "DIVAN_POWDER_COATING", "DIVAN_PENDANT",
            "DIVAN_HELMET", "DIVAN_CHESTPLATE", "DIVAN_LEGGINGS", "DIVAN_BOOTS", "MITHRIL_NECKLACE", "MITHRIL_CLOAK", "MITHRIL_BELT",
            "MITHRIL_GAUNTLET", "TITANIUM_NECKLACE", "TITANIUM_CLOAK", "TITANIUM_BELT", "TITANIUM_GAUNTLET", "TITANIUM_ARTIFACT",
            "TITANIUM_RELIC", "TITANIUM_TALISMAN", "TITANIUM_RING", "AMBER_NECKLACE", "AMBER_CLOAK", "AMBER_BELT", "AMBER_GAUNTLET",
            "AMBER_MATERIAL", "JASPER_CRYSTAL", "POWER_CRYSTAL", "PLASMA_NUCLEUS", "TUNGSTEN_KEYCHAIN", "TUNGSTEN_REGULATOR",
            "ROCK_GEMSTONE", "STARFALL", "ENCHANTED_ROCK", "BASALT_PICKAXE", "MITHRIL_PICKAXE", "STONK_PICKAXE", "TITANIUM_PICKAXE",
            "FERMENTO", "AMBER_PICKAXE", "JUNGLE_PICKAXE", "ROYAL_PIGEON", "LAVA_ROCK", "SHATTERED_LOCKET",
            "DWARVEN_HELMET", "DWARVEN_CHESTPLATE", "DWARVEN_LEGGINGS", "DWARVEN_BOOTS", "ANCIENT_CLAW", "STARLIGHT_WAND",
            "RECOMBOBULATOR_3000", "BOTTLE_OF_JYRRE", "FLAMING_FIST", "PLASMA_BUCKET", "PLASMA_GRIMOIRE",
            "SUSPICIOUS_SCRAP", "BEJEWELED_COLLAR", "GEMSTONE_GAUNTLET", "FORGE_SCROLL", "ENCHANTED_FORGE_PLATE",
            "MITHRIL_COMPASS", "MITHRIL_GOLEM_HEART", "MIDAS_PICKAXE", "AMBER_HELMET", "AMBER_CHESTPLATE", "AMBER_LEGGINGS", "AMBER_BOOTS",
            "GLACITE_HELMET", "GLACITE_CHESTPLATE", "GLACITE_LEGGINGS", "GLACITE_BOOTS", "GLACITE_NECKLACE", "GLACITE_CLOAK",
            "GLACITE_BELT", "GLACITE_GAUNTLET", "SKELETON_KEY", "ROCK_CANDY", "PERFECT_HELMET_1", "PERFECT_CHESTPLATE_1",
            "PERFECT_LEGGINGS_1", "PERFECT_BOOTS_1", "ABIPHONE_FLIP", "AMBER_AMULET"
    };

    /** One forge recipe as stored in the cache file. */
    public static final class Recipe {
        public String id;
        public int count = 1;
        public long seconds;
        public double coins;
        public Map<String, Double> inputs = new LinkedHashMap<>();
    }

    public record Input(String id, String name, double qty, double unit, double total, boolean bazaar) { }

    public record Result(String id, String name, int count, long seconds, double effSeconds, double cost, double coins,
                         double revenue, double profit, double perHourSlot, double perHourAll, double demandPerHour,
                         boolean outBazaar, List<Input> inputs, double score) {
        public double roi() { return cost + coins <= 0 ? 0 : profit / (cost + coins) * 100; }
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private volatile List<Recipe> recipes = List.of();
    private volatile List<Result> results = List.of();
    private volatile boolean downloading = false;
    private volatile long lastTry = 0;
    private volatile int lastHash = 0;
    private volatile long lastBins = -1;
    public volatile String status = "Loading forge recipes...";
    public volatile int skipped = 0;

    public List<Result> results() { return results; }
    public boolean ready() { return !recipes.isEmpty(); }

    // ================================================================ recipes
    public void load() {
        CompletableFuture.runAsync(() -> {
            long age = Long.MAX_VALUE;
            try {
                if (Files.exists(CACHE)) {
                    List<Recipe> list = GSON.fromJson(Files.readString(CACHE), new TypeToken<List<Recipe>>() { }.getType());
                    if (list != null && !list.isEmpty()) {
                        recipes = list;
                        status = list.size() + " forge recipes (saved copy)";
                        age = System.currentTimeMillis() - Files.getLastModifiedTime(CACHE).toMillis();
                    }
                }
            } catch (Exception e) { status = "Could not read saved forge recipes"; }
            if (age > 24L * 3600_000L) download();
        });
    }

    /** Retries the download now and then while there are no recipes (e.g. no connection at start-up). */
    public void maybeRetry() {
        if (recipes.isEmpty() && !downloading && System.currentTimeMillis() - lastTry > 10 * 60_000L) download();
    }

    private void download() {
        if (downloading) return;
        downloading = true;
        lastTry = System.currentTimeMillis();
        status = "Downloading forge recipes...";
        ExecutorService pool = Executors.newFixedThreadPool(8, r -> { Thread t = new Thread(r, "airflow-forge"); t.setDaemon(true); return t; });
        try {
            List<CompletableFuture<Recipe>> jobs = new ArrayList<>();
            for (String id : SEED) jobs.add(CompletableFuture.supplyAsync(() -> fetch(id), pool));
            List<Recipe> out = new ArrayList<>();
            int ok = 0;
            for (CompletableFuture<Recipe> j : jobs) {
                try { Recipe r = j.join(); if (r != null) { out.add(r); ok++; } } catch (Exception ignored) { }
            }
            if (out.isEmpty()) {
                status = recipes.isEmpty() ? "No forge recipes could be downloaded (GitHub unreachable?). Retrying later." : status;
            } else {
                recipes = out;
                status = out.size() + " forge recipes (updated)";
                try { Files.createDirectories(Config.DIR); Files.writeString(CACHE, GSON.toJson(out)); } catch (Exception ignored) { }
            }
        } finally { pool.shutdown(); downloading = false; }
    }

    private Recipe fetch(String id) {
        try {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(REPO + id + ".json")).timeout(Duration.ofSeconds(15))
                    .header("User-Agent", "Airflow-Mod").GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) return null;
            return parseItem(id, r.body());
        } catch (Exception e) { return null; }
    }

    /** Reads the forge recipe of one NEU item file; null if the item has none. */
    static Recipe parseItem(String id, String body) {
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        if (!root.has("recipes") || !root.get("recipes").isJsonArray()) return null;
        for (JsonElement e : root.getAsJsonArray("recipes")) {
            if (!e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            String type = o.has("type") ? o.get("type").getAsString() : "";
            if (!type.equalsIgnoreCase("forge")) continue;
            if (!o.has("duration") || !o.has("inputs") || !o.get("inputs").isJsonArray()) continue;
            Recipe rec = new Recipe();
            rec.id = o.has("overrideOutputId") ? o.get("overrideOutputId").getAsString() : id;
            rec.count = o.has("count") ? Math.max(1, (int) Math.round(o.get("count").getAsDouble())) : 1;
            rec.seconds = Math.round(o.get("duration").getAsDouble());
            for (JsonElement in : o.getAsJsonArray("inputs")) {
                String s = in.getAsString();
                int i = s.lastIndexOf(':');
                String key = i < 0 ? s : s.substring(0, i);
                double q = 1;
                try { if (i >= 0) q = Double.parseDouble(s.substring(i + 1)); } catch (NumberFormatException ignored) { }
                if (key.equals("SKYBLOCK_COIN")) rec.coins += q; else rec.inputs.merge(key, q, Double::sum);
            }
            if (rec.seconds > 0 && !rec.inputs.isEmpty()) return rec;
        }
        return null;
    }

    // ================================================================ ranking
    /** Recomputes the list when prices or settings changed. Cheap (about 100 recipes), so it runs on the tick. */
    public void update(Bazaar bazaar, Pricing pricing, Config cfg) {
        maybeRetry();
        if (recipes.isEmpty() || bazaar.prices().isEmpty()) return;
        int hash = Objects.hash(bazaar.lastUpdate(), pricing.binVersion(), pricing.itemsLoaded(), recipes.size(), cfg.forgeBuyOrders,
                cfg.forgeSellInstantly, cfg.bazaarTaxPercent, cfg.forgeSlots, cfg.quickForgePercent);
        if (hash == lastHash) return;
        lastHash = hash;
        results = rank(recipes, bazaar.prices(), pricing, cfg);
    }

    static double ahFee(double p) {
        double creation = p < 10e6 ? 0.01 : p < 100e6 ? 0.02 : 0.025;
        return p * creation + (p >= 1e6 ? p * 0.01 : 0);
    }

    List<Result> rank(List<Recipe> list, Map<String, Bazaar.Price> bz, Pricing pricing, Config c) {
        List<Result> out = new ArrayList<>();
        int skip = 0;
        int slots = Math.max(1, c.forgeSlots);
        double speed = 1.0 - Math.max(0, Math.min(30, c.quickForgePercent)) / 100.0;
        double tax = c.bazaarTaxPercent / 100.0;
        for (Recipe r : list) {
            double cost = 0;
            boolean bad = false;
            List<Input> ins = new ArrayList<>();
            for (Map.Entry<String, Double> en : r.inputs.entrySet()) {
                String id = en.getKey();
                double q = en.getValue();
                Bazaar.Price p = bz.get(id);
                double total;
                boolean isBz = p != null && p.instaBuy() > 0;
                if (isBz) {
                    total = c.forgeBuyOrders && p.instaSell() > 0 ? q * p.buyOrder() : p.walkBuy(q * slots) / slots;
                } else {
                    double bin = pricing.binPrice(id);
                    if (bin <= 0) { bad = true; break; }
                    total = q * bin;
                }
                ins.add(new Input(id, pricing.nameOf(id), q, total / q, total, isBz));
                cost += total;
            }
            if (bad) { skip++; continue; }
            Bazaar.Price op = bz.get(r.id);
            boolean outBz = op != null && op.instaBuy() > 0;
            double rev, demand;
            if (outBz) {
                double each = c.forgeSellInstantly ? op.walkSell(r.count * (double) slots) / (r.count * (double) slots) : op.sellOffer();
                if (each <= 0) { skip++; continue; }
                rev = each * r.count * (1 - tax);
                demand = op.instantBuyPerHour() * Math.max(0.05, c.marketShare);
            } else {
                continue;   // only items that sell on the Bazaar: drills, armor and other AH items can't be sold in bulk
            }
            double profit = rev - cost - r.coins;
            if (profit <= 0) continue;
            double eff = r.seconds * speed;
            double perSlot = profit * 3600.0 / eff;
            double made = slots * r.count * 3600.0 / eff;   // items per hour with every slot on this recipe
            double f = outBz && made > 0 ? Math.min(1.0, demand / made) : 1.0;
            out.add(new Result(r.id, pricing.nameOf(r.id), r.count, r.seconds, eff, cost, r.coins, rev, profit, perSlot, perSlot * slots,
                    demand, outBz, ins, perSlot * Math.sqrt(Math.max(f, 0.01))));
        }
        skipped = skip;
        out.sort(Comparator.comparingDouble((Result x) -> x.score()).reversed());
        return out;
    }
}
