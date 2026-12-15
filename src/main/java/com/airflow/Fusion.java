package com.airflow;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Shard fusion flips. Recipes come from SkyShards (skyshards.com, MIT): bundled in the jar and refreshed online.
 * Every recipe is priced from the Bazaar, then ranked by profit PER HOUR, where the hourly amount is limited by
 * how fast the market actually buys the inputs and sells the output (weekly trade volume).
 */
public final class Fusion {
    public enum BuyMode { BUY_ORDER, INSTA_BUY }

    /** Everything the ranking learned for one price snapshot; needed later to build a shopping plan. */
    static final class Snap {
        Data d; int[][] choice; int top; Map<String, Bazaar.Price> prices; boolean sellInstantly; double keep;
    }

    /**
     * One ranked flip. fusionsPerHour is what the market allows (SkyShards formula), effPerHour is that
     * capped by how many fusions your budget pays for.
     */
    public record Result(String output, String a, String b, int aQty, int bQty, int outQty,
                         double cost, double revenue, double fusionsPerHour, double effPerHour, String limit,
                         int depth, boolean aFused, boolean bFused, int outIdx, int recipeIdx, Snap snap,
                         long planFusions, double paid, double planProfit, long planOut, double sellFph) {
        public double profit() { return revenue - cost; }
        public double roi() { return cost <= 0 ? 0 : profit() / cost * 100; }
        /** Profit per hour of fusing only: how fast you can buy the shards and fuse them. Sale speed is not counted. */
        public double profitPerHour() { return profit() * effPerHour; }
        /** Ranking score: profit per hour, nudged up for results the market buys faster (square root, so sale time counts only a little). */
        public double score() {
            double f = effPerHour > 0 ? Math.min(1.0, sellFph / effPerHour) : 1.0;
            return profitPerHour() * Math.sqrt(Math.max(f, 0));
        }
        /** Hours the market needs to take the whole planned amount (SkyShards pace). */
        public double hoursForPlan() { return planFusions > 0 && fusionsPerHour > 0 ? planFusions / fusionsPerHour : 0; }
        /** Coins you tie up for the fusions of one hour. */
        public double invest() { return cost * effPerHour; }
    }

    /** One raw shard to buy. insta = average price when insta buying the whole quantity. */
    public record Mat(String name, long qty, double order, double insta, double spreadPct, double extra,
                      double fillHours, boolean useOrder, double instaTotal, boolean thin, double sellVol) {
        public double cost(boolean orders) { return orders ? qty * order : instaTotal; }
        public double chosenCost() { return cost(useOrder); }
    }

    /** A full shopping list and fusion order for one hour of flipping a Result. */
    public static final class Plan {
        public String output; public int fusions, depth, outPerFusion;
        public final List<String> steps = new ArrayList<>();
        public final List<Mat> mats = new ArrayList<>();
        public double revenueInsta, revenueOffer, offerFillHours, revenueChosen;
        public boolean sellThin;
        public double profit() { return revenueChosen - costMix; }
        public double costOrders, costInsta, costMix;
        public long totalOut;
    }

    /** Recipes flattened into arrays (about 130,000 combinations), so ranking them takes milliseconds. */
    static final class Data {
        String[] id, name;
        int[] fuse;
        int[] rOut, rQty, rA, rB;
        int recipes;
        String source;
    }

    private static final Path CACHE = Config.DIR.resolve("fusion-data.json");
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private volatile Data data;
    private volatile List<Result> orderResults = List.of(), instaResults = List.of();
    private volatile boolean computing = false, downloading = false;
    private volatile long lastStamp = 0, lastDownload = 0;
    private volatile int lastHash = 0;
    public volatile String status = "Loading fusion recipes...";

    public List<Result> results(BuyMode mode) { return mode == BuyMode.BUY_ORDER ? orderResults : instaResults; }
    public boolean ready() { return data != null; }

    // ================================================================ loading
    /** Loads the cached or bundled recipes (in the background), then tries to refresh them online. */
    public void load(Config cfg) {
        CompletableFuture.runAsync(() -> {
            try {
                Data d = null;
                if (Files.exists(CACHE)) {
                    try { d = parse(Files.readString(CACHE), "downloaded"); } catch (Exception ignored) { }
                }
                if (d == null) {
                    try (InputStream in = Fusion.class.getResourceAsStream("/assets/airflow/fusion-data.json")) {
                        if (in == null) throw new IllegalStateException("bundled recipes missing");
                        d = parse(new String(in.readAllBytes(), StandardCharsets.UTF_8), "bundled");
                    }
                }
                data = d;
                status = d.recipes + " recipes for " + d.id.length + " shards (" + d.source + ")";
            } catch (Exception e) {
                status = "Could not load recipes: " + e.getMessage();
            }
            refreshOnline(cfg);
        });
    }

    /** Called from the tick: re-downloads the recipe list every 12 hours. */
    public void maybeRefresh(Config cfg) {
        if (System.currentTimeMillis() - lastDownload > 12L * 3600_000L) refreshOnline(cfg);
    }

    private void refreshOnline(Config cfg) {
        if (downloading || cfg.fusionDataUrl == null || cfg.fusionDataUrl.isBlank()) return;
        downloading = true;
        lastDownload = System.currentTimeMillis();
        http.sendAsync(HttpRequest.newBuilder(URI.create(cfg.fusionDataUrl)).timeout(Duration.ofSeconds(60))
                        .header("User-Agent", "Airflow-Mod").GET().build(), HttpResponse.BodyHandlers.ofString())
                .thenAccept(r -> {
                    try {
                        if (r.statusCode() != 200) throw new IllegalStateException("HTTP " + r.statusCode());
                        Data d = parse(r.body(), "updated online");
                        Files.createDirectories(Config.DIR);
                        Files.writeString(CACHE, r.body());
                        data = d;
                        lastStamp = 0; // force a re-rank with the new recipes
                        status = d.recipes + " recipes for " + d.id.length + " shards (" + d.source + ")";
                    } catch (Exception e) {
                        AirflowClient.LOGGER.info("Recipe refresh skipped: {}", e.getMessage());
                    } finally { downloading = false; }
                })
                .exceptionally(e -> { downloading = false; return null; });
    }

    /** Parses the SkyShards fusion-data.json format: recipes[output][outputQuantity] = [[inputA, inputB], ...]. */
    static Data parse(String json, String source) {
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        JsonObject shards = root.getAsJsonObject("shards");
        int n = shards.size();
        Data d = new Data();
        d.id = new String[n]; d.name = new String[n]; d.fuse = new int[n];
        Map<String, Integer> index = new HashMap<>();
        int i = 0;
        for (Map.Entry<String, JsonElement> e : shards.entrySet()) {
            JsonObject s = e.getValue().getAsJsonObject();
            d.id[i] = s.get("internal_id").getAsString();
            d.name[i] = s.get("name").getAsString();
            d.fuse[i] = s.has("fuse_amount") ? s.get("fuse_amount").getAsInt() : 1;
            index.put(e.getKey(), i++);
        }
        int cap = 1 << 16;
        int[] out = new int[cap], qty = new int[cap], ra = new int[cap], rb = new int[cap];
        int count = 0;
        for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("recipes").entrySet()) {
            Integer o = index.get(e.getKey());
            if (o == null) continue;
            for (Map.Entry<String, JsonElement> q : e.getValue().getAsJsonObject().entrySet()) {
                int quantity = Integer.parseInt(q.getKey());
                for (JsonElement pair : q.getValue().getAsJsonArray()) {
                    JsonArray p = pair.getAsJsonArray();
                    Integer a = index.get(p.get(0).getAsString()), b = index.get(p.get(1).getAsString());
                    if (a == null || b == null) continue;
                    if (count == out.length) {
                        out = Arrays.copyOf(out, count * 2); qty = Arrays.copyOf(qty, count * 2);
                        ra = Arrays.copyOf(ra, count * 2); rb = Arrays.copyOf(rb, count * 2);
                    }
                    out[count] = o; qty[count] = quantity; ra[count] = a; rb[count] = b; count++;
                }
            }
        }
        d.rOut = out; d.rQty = qty; d.rA = ra; d.rB = rb; d.recipes = count; d.source = source;
        if (count == 0) throw new IllegalStateException("no recipes in data");
        return d;
    }

    // ================================================================ ranking
    /** Re-ranks in the background when Bazaar prices or fusion settings changed. Cheap to call every tick. */
    public void update(Bazaar bazaar, Config cfg) {
        Data d = data;
        long stamp = bazaar.lastUpdate();
        if (d == null || stamp == 0 || computing) return;
        int hash = Objects.hash(cfg.bazaarTaxPercent, cfg.sellInstantly, cfg.marketShare, cfg.minFusionsPerHour, cfg.budget, cfg.maxChain, cfg.instaBuySpreadPercent);
        if (stamp == lastStamp && hash == lastHash) return;
        computing = true;
        Map<String, Bazaar.Price> prices = bazaar.prices();
        boolean sellInstantly = cfg.sellInstantly;
        double tax = cfg.bazaarTaxPercent, share = cfg.marketShare, minFph = cfg.minFusionsPerHour;
        double budget = cfg.budget;
        int levels = Math.max(1, Math.min(4, cfg.maxChain));
        double thr = cfg.instaBuySpreadPercent;
        CompletableFuture.runAsync(() -> {
            try {
                orderResults = rank(d, prices, BuyMode.BUY_ORDER, sellInstantly, tax, share, minFph, budget, levels, thr);
                instaResults = rank(d, prices, BuyMode.INSTA_BUY, sellInstantly, tax, share, minFph, budget, levels, thr);
                lastStamp = stamp; lastHash = hash;
            } catch (Exception e) {
                AirflowClient.LOGGER.warn("Fusion ranking failed", e);
            } finally { computing = false; }
        });
    }

    /**
     * Ranks every recipe. maxDepth = longest chain allowed: 1 buys both inputs, 2 lets an input be fused from bought
     * shards, and so on (same idea as the SkyShards fusion chains: every shard costs whichever is cheaper, buying it
     * or fusing it). Fusions per hour use the SkyShards rule: the slowest of "how fast the market supplies every raw
     * shard we have to buy" and "how fast the market takes the result", times your market share.
     * With a budget, you can only pay for floor(budget / cost) fusions per hour (your coins are reused once an hour).
     */
    static List<Result> rank(Data d, Map<String, Bazaar.Price> prices, BuyMode mode, boolean sellInstantly,
                             double taxPercent, double share, double minFph, double budget, int maxDepth) {
        return rank(d, prices, mode, sellInstantly, taxPercent, share, minFph, budget, maxDepth, 3.0);
    }

    static List<Result> rank(Data d, Map<String, Bazaar.Price> prices, BuyMode mode, boolean sellInstantly,
                             double taxPercent, double share, double minFph, double budget, int maxDepth, double instaBelow) {
        int n = d.id.length;
        boolean[] ok = new boolean[n];
        double[] buy = new double[n], sell = new double[n], buyRate = new double[n], sellRate = new double[n];
        for (int i = 0; i < n; i++) {
            Bazaar.Price p = prices.get(d.id[i]);
            if (p == null) continue;
            ok[i] = true;
            buy[i] = mode == BuyMode.BUY_ORDER ? p.buyOrder() : p.instaBuy();
            sell[i] = sellInstantly ? p.instaSell() : p.sellOffer();
            // How fast the market takes our trades (only a share of it, since other players trade too):
            // buy orders fill from instant sells, instant buys drain sell offers; the output sells the same way.
            buyRate[i] = (mode == BuyMode.INSTA_BUY ? p.instantBuyPerHour() : p.instantSellPerHour()) * share;
            sellRate[i] = (sellInstantly ? p.instantSellPerHour() : p.instantBuyPerHour()) * share;
        }
        double keep = 1.0 - Math.min(Math.max(taxPercent, 0), 100) / 100.0;

        // Level k = cheapest way to get each shard using at most k fusion steps (level 0 = buy it).
        int top = maxDepth - 1;                       // inputs of the final fusion come from this level
        double[][] cost = new double[maxDepth][];
        int[][] choice = new int[maxDepth][n];
        double[][][] dem = new double[maxDepth][n][];  // raw shards bought per shard made
        cost[0] = new double[n];
        Arrays.fill(choice[0], -1);
        for (int i = 0; i < n; i++) {
            cost[0][i] = ok[i] ? buy[i] : Double.POSITIVE_INFINITY;
            if (ok[i]) { dem[0][i] = new double[n]; dem[0][i][i] = 1; }
        }
        for (int k = 1; k <= top; k++) {
            cost[k] = cost[k - 1].clone();
            Arrays.fill(choice[k], -1);
            for (int r = 0; r < d.recipes; r++) {
                double ca = cost[k - 1][d.rA[r]], cb = cost[k - 1][d.rB[r]];
                if (Double.isInfinite(ca) || Double.isInfinite(cb)) continue;
                int o = d.rOut[r];
                double c = (d.fuse[d.rA[r]] * ca + d.fuse[d.rB[r]] * cb) / d.rQty[r];
                if (c < cost[k][o] * (1 - 1e-9)) { cost[k][o] = c; choice[k][o] = r; }
            }
            for (int s = 0; s < n; s++) {
                int r = choice[k][s];
                if (r < 0) { dem[k][s] = dem[k - 1][s]; continue; }
                int a = d.rA[r], b = d.rB[r];
                double[] da = dem[k - 1][a], db = dem[k - 1][b], out = new double[n];
                double fa = d.fuse[a], fb = d.fuse[b], q = d.rQty[r];
                for (int m = 0; m < n; m++) out[m] = (fa * da[m] + fb * db[m]) / q;
                dem[k][s] = out;
            }
        }

        Snap snap = new Snap();
        snap.d = d; snap.choice = choice; snap.top = top; snap.prices = prices; snap.sellInstantly = sellInstantly; snap.keep = keep;

        Result[] best = new Result[n];
        double[] bestScore = new double[n];
        for (int r = 0; r < d.recipes; r++) {
            int o = d.rOut[r], a = d.rA[r], b = d.rB[r], q = d.rQty[r];
            if (!ok[o]) continue;
            double ca = cost[top][a], cb = cost[top][b];
            if (Double.isInfinite(ca) || Double.isInfinite(cb)) continue;
            int fa = d.fuse[a], fb = d.fuse[b];
            double c = fa * ca + fb * cb;
            double revenue = q * sell[o] * keep;
            double profit = revenue - c;
            if (profit <= 0) continue;
            double budgetN = budget > 0 ? Math.floor(budget / c) : Double.POSITIVE_INFINITY;
            if (budgetN < 1) continue;                      // can't even afford one fusion
            double sellLimit = sellRate[o] / q;      // fusions per hour the output market can absorb (ranking nudge only)
            if (sellLimit <= 0) continue;
            double[] da = dem[top][a], db = dem[top][b];
            double buyLimit = Double.POSITIVE_INFINITY;
            int lim = -1;
            for (int m = 0; m < n; m++) {
                double need = fa * da[m] + fb * db[m];
                if (need <= 1e-12) continue;
                double lm = buyRate[m] / need;
                if (lm < buyLimit) { buyLimit = lm; lim = m; }
            }
            double perHour = buyLimit;               // fusion time only: how fast the raw shards can be bought
            if (perHour < minFph) continue;
            double eff = Math.min(perHour, budgetN);
            double score = profit * eff * Math.sqrt(Math.min(1.0, sellLimit / eff));
            if (score > bestScore[o]) {
                bestScore[o] = score;
                String limit = budgetN < perHour ? "your budget" : d.name[lim] + " supply";
                boolean aF = depthOf(snap, a, top) > 0, bF = depthOf(snap, b, top) > 0;
                int depth = 1 + Math.max(depthOf(snap, a, top), depthOf(snap, b, top));
                best[o] = new Result(d.name[o], d.name[a], d.name[b], fa, fb, q, c, revenue, perHour, eff, limit,
                        depth, aF, bF, o, r, snap, 0, 0, 0, 0, sellLimit);
            }
        }
        List<Result> out = new ArrayList<>();
        for (Result r : best) if (r != null) out.add(r);
        out.sort(Comparator.comparingDouble(Result::score).reversed());
        // Scale each flip to the budget (or one hour) and re-price it with the real order book depth,
        // so what is shown is what you would actually pay and earn.
        List<Result> scaled = new ArrayList<>();
        for (int i = 0; i < out.size(); i++) {
            Result r = out.get(i);
            if (i >= 150) { scaled.add(r); continue; }
            Plan p = plan(r, budget, instaBelow);
            if (p.fusions <= 0 || p.profit() <= 0 || (budget > 0 && p.costMix > budget * 1.02)) continue;
            scaled.add(new Result(r.output(), r.a(), r.b(), r.aQty(), r.bQty(), r.outQty(),
                    p.costMix / p.fusions, p.revenueChosen / p.fusions, r.fusionsPerHour(), Math.min(r.fusionsPerHour(), p.fusions), r.limit(),
                    r.depth(), r.aFused(), r.bFused(), r.outIdx(), r.recipeIdx(), r.snap(),
                    p.fusions, p.costMix, p.profit(), p.totalOut, r.sellFph()));
        }
        scaled.sort(Comparator.comparingDouble(Result::score).reversed());
        return List.copyOf(scaled);
    }

    /** Fusion steps on the longest branch needed to get shard s at the given level (0 = just buy it). */
    private static int depthOf(Snap sn, int s, int level) {
        int k = level;
        while (k > 0 && sn.choice[k][s] < 0) k--;
        if (k == 0) return 0;
        int r = sn.choice[k][s];
        return 1 + Math.max(depthOf(sn, sn.d.rA[r], k - 1), depthOf(sn, sn.d.rB[r], k - 1));
    }

    // ================================================================ shopping plan
    /**
     * Expands a flip into the exact fusions to do and the raw shards to buy for one hour (as many fusions as the
     * market and your budget allow). Each raw shard is judged on its own: a buy order saves the spread, but only
     * makes sense when the spread is wide enough and the order fills in a reasonable time. Otherwise insta buy.
     */
    public static Plan plan(Result res, double budget, double instaBelowSpreadPct) {
        if (budget <= 0) return buildPlan(res, Math.max(1, (int) Math.floor(res.effPerHour() + 1e-9)), instaBelowSpreadPct);
        // Scale up to the largest number of fusions whose total price (all raw shards, insta buy or buy order) stays within the budget.
        long hi = (long) Math.floor(budget / Math.max(res.cost() * 0.5, 1e-9)) + 2;
        hi = Math.min(hi, 50_000_000L);
        long lo = 1;
        if (buildPlan(res, 1, instaBelowSpreadPct).costMix > budget) return buildPlan(res, 1, instaBelowSpreadPct);
        while (lo < hi) {
            long mid = (lo + hi + 1) >>> 1;
            if (buildPlan(res, (int) mid, instaBelowSpreadPct).costMix <= budget) lo = mid; else hi = mid - 1;
        }
        long n = lo;
        for (int i = 0; i < 25 && buildPlan(res, (int) (n + 1), instaBelowSpreadPct).costMix <= budget; i++) n++;
        return buildPlan(res, (int) n, instaBelowSpreadPct);
    }

    static Plan buildPlan(Result res, int fusions, double instaBelowSpreadPct) {
        Snap sn = res.snap();
        Data d = sn.d;
        Plan p = new Plan();
        p.output = res.output(); p.fusions = fusions; p.depth = res.depth(); p.outPerFusion = res.outQty();
        p.totalOut = (long) fusions * res.outQty();

        Map<Integer, Double> req = new LinkedHashMap<>();                 // shard -> amount wanted at this level
        int r0 = res.recipeIdx();
        req.merge(d.rA[r0], (double) fusions * d.fuse[d.rA[r0]], Double::sum);
        req.merge(d.rB[r0], (double) fusions * d.fuse[d.rB[r0]], Double::sum);
        Map<Integer, Double> raw = new LinkedHashMap<>();
        List<String> stepsTopDown = new ArrayList<>();
        for (int k = sn.top; k >= 0; k--) {
            Map<Integer, Double> next = new LinkedHashMap<>();
            for (Map.Entry<Integer, Double> e : req.entrySet()) {
                int s = e.getKey();
                double qty = e.getValue();
                int r = sn.choice[k][s];
                if (k == 0 || r < 0) {
                    if (k == 0) raw.merge(s, qty, Double::sum); else next.merge(s, qty, Double::sum);
                    continue;
                }
                int a = d.rA[r], b = d.rB[r], q = d.rQty[r];
                long crafts = (long) Math.ceil(qty / q - 1e-9);
                stepsTopDown.add(crafts + "x  " + d.fuse[a] + " " + d.name[a] + " + " + d.fuse[b] + " " + d.name[b]
                        + "  >  " + q + " " + d.name[s] + "   (" + (crafts * q) + " made)");
                next.merge(a, (double) crafts * d.fuse[a], Double::sum);
                next.merge(b, (double) crafts * d.fuse[b], Double::sum);
            }
            req = next;
        }
        // Do the deepest fusions first, the final one last.
        for (int i = stepsTopDown.size() - 1; i >= 0; i--) p.steps.add(stepsTopDown.get(i));
        p.steps.add(fusions + "x  " + d.fuse[d.rA[r0]] + " " + d.name[d.rA[r0]] + " + " + d.fuse[d.rB[r0]] + " "
                + d.name[d.rB[r0]] + "  >  " + res.outQty() + " " + d.name[d.rOut[r0]] + "   (" + p.totalOut + " made)");

        for (Map.Entry<Integer, Double> e : raw.entrySet()) {
            int s = e.getKey();
            Bazaar.Price pr = sn.prices.get(d.id[s]);
            if (pr == null) continue;
            long qty = (long) Math.ceil(e.getValue() - 1e-9);
            double order = pr.buyOrder();
            double instaTotal = pr.walkBuy(qty);
            double insta = qty > 0 ? instaTotal / qty : pr.instaBuy();
            boolean thin = pr.buyThin(qty);
            double spread = order > 0 ? (insta - order) / order * 100 : 0;
            double fill = (pr.buyOrderTop() + qty) / Math.max(pr.instantSellPerHour(), 1e-9);
            // Insta buy when the spread is small (nothing worth waiting for) or the order would take too long.
            boolean useOrder = spread > instaBelowSpreadPct && fill <= MAX_FILL_HOURS;
            p.mats.add(new Mat(d.name[s], qty, order, insta, spread, instaTotal - order * qty, fill, useOrder, instaTotal, thin, pr.instantSellPerHour()));
        }
        p.mats.sort(Comparator.comparingDouble((Mat m) -> m.instaTotal()).reversed());
        for (Mat m : p.mats) { p.costOrders += m.cost(true); p.costInsta += m.cost(false); p.costMix += m.chosenCost(); }

        Bazaar.Price op = sn.prices.get(d.id[res.outIdx()]);
        if (op != null) {
            p.revenueInsta = op.walkSell(p.totalOut) * sn.keep;
            p.sellThin = op.sellThin(p.totalOut);
            p.revenueOffer = p.totalOut * op.sellOffer() * sn.keep;
            p.offerFillHours = (op.sellOfferTop() + p.totalOut) / Math.max(op.instantBuyPerHour(), 1e-9);
        }
        p.revenueChosen = sn.sellInstantly ? p.revenueInsta : p.revenueOffer;
        return p;
    }

    /** A buy order that would take longer than this to fill is not worth waiting for. */
    public static final double MAX_FILL_HOURS = 3.0;
}
