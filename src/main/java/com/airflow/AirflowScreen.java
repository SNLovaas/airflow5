package com.airflow;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Airflow menu in the SkyHanni (MoulConfig) look: light-gray Minecraft panels with a black outline,
 * category tabs on the left and green/red ON/OFF switches. Drawn by hand, no vanilla widgets.
 */
public final class AirflowScreen extends Screen {
    // ---- Palette (dark SkyHanni / MoulConfig look) ----
    private static final int BLACK = 0xFF000000, FILL = 0xFF1B1B20, PANEL = 0xFF202026, LINE = 0xFF0A0A0D, WHITE = 0xFFFFFFFF;
    private static final int HOVER = 0xFF34343E, CARD = 0xFF272730;
    private static final int TEXT = 0xFFE8E8E8, MUTED = 0xFF9A9AA6, GOOD = 0xFF55FF55, BAD = 0xFFFF5555;
    private static final int CYAN = 0xFF55FFFF, PURPLE = 0xFFA478FF;
    private static final int ON = 0xFF5AC54F, ON_IN = 0xFF33984B, OFF = 0xFFC42430, OFF_IN = 0xFF891E2B, EDGE = 0xFF000000;
    private static final int DIM = 0xA0000000;

    private static final long[] MIN_PRESETS = {1_000_000L, 2_000_000L, 5_000_000L, 10_000_000L, 20_000_000L, 50_000_000L, 100_000_000L};

    private enum Tab {
        TRACKER("Archfiend"), FUSION_ORDER("Fusion: Order"), FUSION_INSTA("Fusion: Insta"), SETTINGS("Settings");
        final String label;
        Tab(String l) { label = l; }
    }

    private record Hit(int x, int y, int w, int h, Runnable action) { }

    private static Tab tab = Tab.TRACKER;
    private static int scroll = 0;

    // Fusion tab state: budget text box and the opened flip (detail page)
    private static String budgetText = null;
    private static boolean budgetFocus = false, budgetBad = false;
    private static Fusion.Result detail = null;
    private static Fusion.Plan detailPlan = null;
    private static int detailScroll = 0, detailVisible = 1, detailTotal = 0;

    private record Line(String left, String right, int lc, int rc) { }

    private final List<Hit> hits = new ArrayList<>();
    private int mx, my;
    private int visibleRows = 1, totalRows = 0;

    public AirflowScreen() { super(Component.literal("Airflow")); }

    @Override public boolean isPauseScreen() { return false; }

    // ===================================================================== render
    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        hits.clear();
        mx = mouseX; my = mouseY;
        g.fill(0, 0, width, height, DIM);

        int ww = Math.min(width - 16, 470), wh = Math.min(height - 16, 290);
        int wx = (width - ww) / 2, wy = (height - wh) / 2;
        bevel(g, wx, wy, ww, wh, FILL);

        // Header bar
        bevel(g, wx + 4, wy + 4, ww - 8, 20, PANEL);
        String t1 = "Airflow", t2 = "  Hypixel SkyBlock profit tools";
        int hx = wx + (ww - font.width(t1 + t2)) / 2;
        text(g, t1, hx, wy + 10, CYAN);
        text(g, t2, hx + font.width(t1), wy + 10, MUTED);
        smallButton(g, wx + ww - 22, wy + 6, 16, 16, "x", this::onClose);

        // Categories (left)
        int lx = wx + 4, ly = wy + 28, lw = 118, lh = wh - 32;
        bevel(g, lx, ly, lw, lh, PANEL);
        String cat = "Categories";
        text(g, cat, lx + (lw - font.width(cat)) / 2, ly + 7, PURPLE);
        g.fill(lx + 6, ly + 19, lx + lw - 6, ly + 20, LINE);
        int ty = ly + 26;
        for (Tab t : Tab.values()) {
            categoryTab(g, t, lx + 4, ty, lw - 8, 20);
            ty += 22;
        }
        text(g, "Open: /airflow", lx + 6, wy + wh - 26, MUTED);
        text(g, "Move HUD: /airflow move", lx + 6, wy + wh - 15, MUTED);

        // Content panel (right)
        int px = wx + 126, py = wy + 28, pw = ww - 130, ph = wh - 32;
        bevel(g, px, py, pw, ph, PANEL);
        int cx = px + 8, cy = py + 8, cw = pw - 16, ch = ph - 14;
        switch (tab) {
            case TRACKER -> drawTracker(g, cx, cy, cw, ch);
            case FUSION_ORDER -> drawFusion(g, cx, cy, cw, ch, Fusion.BuyMode.BUY_ORDER);
            case FUSION_INSTA -> drawFusion(g, cx, cy, cw, ch, Fusion.BuyMode.INSTA_BUY);
            case SETTINGS -> drawSettings(g, cx, cy, cw, ch);
        }
    }

    // ===================================================================== tabs
    private void drawTracker(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        Config c = AirflowClient.config;
        heading(g, "High Class Archfiend Tracker", "Profit and loss from doubled and deleted drops", x, y);
        int ty = y + 24;
        int half = (w - 6) / 2;
        compactToggle(g, x, ty, half, "Tracker", c.trackerEnabled, v -> c.trackerEnabled = v);
        compactToggle(g, x + half + 6, ty, half, "Show on screen", c.hudVisible, v -> c.hudVisible = v);
        ty += 26;
        int bw = (w - 9) / 4;
        button(g, x, ty, bw, 18, "Move HUD", () -> Minecraft.getInstance().gui.setScreen(new HudPositionScreen(this)));
        button(g, x + (bw + 3), ty, bw, 18, "View: " + (c.showTotalMode ? "All time" : "Session"),
                () -> { c.showTotalMode = !c.showTotalMode; c.save(); });
        button(g, x + 2 * (bw + 3), ty, bw, 18, "Reset session", () -> AirflowClient.tracker.resetSession());
        button(g, x + 3 * (bw + 3), ty, bw, 18, "Reset all", () -> AirflowClient.tracker.resetTotal());
        ty += 24;

        // Live preview: exactly what the on-screen box shows
        int ph = y + h - ty;
        bevel(g, x, ty, w, ph, 0xFF101013);
        if (!c.trackerEnabled) {
            text(g, "Tracker is turned off.", x + 8, ty + 8, 0xFFFFFFFF);
            return;
        }
        List<String> lines = TrackerHud.lines();
        int tw = TrackerHud.width(font, lines) + 6, th = lines.size() * TrackerHud.LINE + 6;
        float scale = Math.min(1.0f, Math.min((ph - 8) / (float) th, (w - 8) / (float) tw));
        scale = Math.max(0.5f, scale);
        TrackerHud.draw(g, Minecraft.getInstance(), x + 7, ty + 7, scale, lines, false);
    }

    private void drawFusion(GuiGraphicsExtractor g, int x, int y, int w, int h, Fusion.BuyMode mode) {
        Config c = AirflowClient.config;
        if (budgetText == null) budgetText = c.budget > 0 ? String.valueOf(c.budget) : "";
        if (detail != null) { drawDetail(g, x, y, w, h); return; }
        boolean order = mode == Fusion.BuyMode.BUY_ORDER;
        text(g, order ? "Best Fusion Flips: Buy Order" : "Best Fusion Flips: Insta Buy", x, y, WHITE);
        text(g, trim("Ranked by profit per hour. Click a flip for its shopping list.", w), x, y + 11, MUTED);
        if (!c.fusionEnabled) { banner(g, x, y + 26, w, "Fusion list is turned off. Enable it in Settings."); return; }

        // Controls: budget box, chain length, refresh
        int cy = y + 24;
        text(g, "Budget", x, cy + 5, TEXT);
        int bx = x + 38, bw = 92;
        g.fill(bx, cy, bx + bw, cy + 18, budgetFocus ? CYAN : (budgetBad ? OFF : BLACK));
        g.fill(bx + 1, cy + 1, bx + bw - 1, cy + 17, 0xFF101010);
        String shown;
        if (budgetFocus) shown = budgetText + ((System.currentTimeMillis() / 500) % 2 == 0 ? "_" : "");
        else shown = c.budget > 0 ? TrackerHud.coins(c.budget) : "No limit";
        text(g, trim(shown, bw - 8), bx + 4, cy + 5, budgetFocus || c.budget > 0 ? 0xFFFFFFFF : 0xFF888888);
        hits.add(new Hit(bx, cy, bw, 18, () -> budgetFocus = true));
        int chx = bx + bw + 6;
        button(g, chx, cy, 84, 18, "Max chain: " + c.maxChain, () -> { c.maxChain = c.maxChain % 4 + 1; c.save(); scroll = 0; });
        button(g, x + w - 58, cy, 58, 18, "Refresh", () -> AirflowClient.bazaar.refresh());
        int top = cy + 22;
        text(g, trim((budgetFocus ? "Total coins to spend, e.g. 200m. Press Enter.  " : "")
                + "Buy: " + (order ? "buy orders" : "insta buy") + "  Sell: " + (c.sellInstantly ? "insta sell" : "sell offer")
                + "  Tax " + c.bazaarTaxPercent + "%  Share " + Math.round(c.marketShare * 100) + "%", w), x, top, MUTED);
        top += 13;

        Bazaar bz = AirflowClient.bazaar;
        Fusion fu = AirflowClient.fusion;
        List<Fusion.Result> res = fu.results(mode);
        totalRows = res.size();
        int rowH = 34;
        visibleRows = Math.max(1, (h - (top - y) - 12) / rowH);
        scroll = Math.max(0, Math.min(scroll, Math.max(0, totalRows - visibleRows)));

        if (res.isEmpty()) {
            banner(g, x, top, w, bz.lastUpdate() == 0 || !fu.ready()
                    ? "Waiting for Bazaar prices and recipes..."
                    : (c.budget > 0 ? "No profitable flip fits this budget. Try a bigger budget or a longer chain." : "No profitable flips with enough volume right now."));
            return;
        }
        for (int i = 0; i < visibleRows && scroll + i < totalRows; i++) {
            Fusion.Result r = res.get(scroll + i);
            int ry = top + i * rowH;
            bevel(g, x, ry, w, rowH - 3, over(x, ry, w, rowH - 3) ? HOVER : CARD);
            String perHour = "+" + TrackerHud.coins(r.profitPerHour()) + "/h";
            int pw = font.width(perHour);
            String l1 = (scroll + i + 1) + ". " + r.aQty() + "x " + r.a() + (r.aFused() ? "*" : "") + " + " + r.bQty() + "x " + r.b()
                    + (r.bFused() ? "*" : "") + " > " + r.outQty() + "x " + r.output() + (r.depth() > 1 ? "  [chain x" + r.depth() + "]" : "");
            text(g, trim(l1, w - pw - 20), x + 7, ry + 5, TEXT);
            text(g, perHour, x + w - 7 - pw, ry + 5, GOOD);
            double hrs = r.hoursForPlan();
            text(g, trim("Fuse " + String.format("%,d", r.planFusions()) + " (" + String.format("%,d", r.planOut()) + " shards)  Paid "
                    + TrackerHud.coins(r.paid()) + "  Profit +" + TrackerHud.coins(r.planProfit())
                    + "  ROI " + String.format("%.1f", r.paid() > 0 ? r.planProfit() / r.paid() * 100 : 0) + "%"
                    + (hrs > 1.5 ? "  ~" + hours(hrs) : ""), w - 14), x + 7, ry + 17, MUTED);
            hits.add(new Hit(x, ry, w, rowH - 3, () -> { openDetail(r); }));
        }
        text(g, trim("Showing " + (scroll + 1) + "-" + Math.min(totalRows, scroll + visibleRows) + " of " + totalRows
                + "  (scroll)   * = fused first   " + bz.status, w), x, y + h - 8, MUTED);
    }

    private void openDetail(Fusion.Result r) {
        Config c = AirflowClient.config;
        detail = r;
        detailPlan = Fusion.plan(r, c.budget, c.instaBuySpreadPercent);
        detailScroll = 0;
        budgetFocus = false;
    }

    // ===================================================================== detail page
    private List<Line> detailLines(Fusion.Result r, Fusion.Plan p) {
        Config c = AirflowClient.config;
        int HEAD = WHITE, GOLD = 0xFFFFAA00;
        List<Line> L = new ArrayList<>();
        L.add(new Line((c.budget > 0 ? "Budget plan: " : "Plan for one hour: ") + String.format("%,d", p.fusions) + " fusion" + (p.fusions == 1 ? "" : "s")
                + " = " + String.format("%,d", p.totalOut) + "x " + p.output, "", TEXT, MUTED));
        if (c.budget > 0) L.add(new Line("Total paid " + TrackerHud.coins(p.costMix) + " of " + TrackerHud.coins(c.budget) + " budget ("
                + String.format("%.1f", p.costMix / c.budget * 100) + "%)", r.hoursForPlan() > 0 ? "market pace: ~" + hours(r.hoursForPlan()) : "", GOOD, MUTED));
        L.add(new Line("Limited by: " + r.limit(), "", MUTED, MUTED));
        L.add(new Line(p.depth > 1 ? "Chain of " + p.depth + " fusion steps: some inputs are fused from cheaper shards first."
                : "Single step: buy both inputs, fuse once.", "", MUTED, MUTED));
        L.add(new Line("Fusion order (do the top ones first)", "", HEAD, HEAD));
        for (int i = 0; i < p.steps.size(); i++) L.add(new Line((i + 1) + ". " + p.steps.get(i), "", TEXT, TEXT));
        L.add(new Line("", "", TEXT, TEXT));
        L.add(new Line("Shopping list: buy order or insta buy?", "", HEAD, HEAD));
        for (Fusion.Mat m : p.mats) {
            String verdict = m.useOrder() ? "BUY ORDER" : "INSTA BUY";
            L.add(new Line(String.format("%,d", m.qty()) + "x " + m.name(), verdict, TEXT, m.useOrder() ? GOOD : GOLD));
            String why = m.useOrder()
                    ? "saves " + TrackerHud.coins(m.extra()) + ", fills in about " + hours(m.fillHours())
                    : (m.spreadPct() <= c.instaBuySpreadPercent ? "spread is only " + String.format("%.1f", m.spreadPct()) + "%, not worth waiting"
                    : "buy order would take about " + hours(m.fillHours()) + " to fill");
            L.add(new Line("   order " + TrackerHud.coins(m.order()) + "  insta avg " + TrackerHud.coins(m.insta()) + (m.thin() ? " (thin!)" : "") + "  (+"
                    + String.format("%.1f", m.spreadPct()) + "%)  " + why, "", MUTED, MUTED));
        }
        L.add(new Line("", "", TEXT, TEXT));
        L.add(new Line("Totals (output sold " + (c.sellInstantly ? "with insta sell" : "as a sell offer") + ")", "", HEAD, HEAD));
        double rev = p.revenueChosen;
        if (p.sellThin) L.add(new Line("Warning: not enough buy orders listed to insta sell all of it at these prices.", "", BAD, BAD));
        L.add(new Line("All insta buy:   cost " + TrackerHud.coins(p.costInsta), "profit " + signed(rev - p.costInsta), TEXT, rev - p.costInsta >= 0 ? GOOD : BAD));
        L.add(new Line("All buy orders:  cost " + TrackerHud.coins(p.costOrders), "profit " + signed(rev - p.costOrders), TEXT, rev - p.costOrders >= 0 ? GOOD : BAD));
        L.add(new Line("Recommended mix: cost " + TrackerHud.coins(p.costMix), "profit " + signed(rev - p.costMix), HEAD, rev - p.costMix >= 0 ? GOOD : BAD));
        if (c.budget > 0) L.add(new Line("Your budget: " + TrackerHud.coins(c.budget), p.costMix <= c.budget ? "fits" : "slightly over", MUTED, p.costMix <= c.budget ? GOOD : BAD));
        L.add(new Line("Sell offer instead: revenue " + TrackerHud.coins(p.revenueOffer) + " (" + signedDiff(p.revenueOffer - p.revenueInsta)
                + " vs insta sell), takes about " + hours(p.offerFillHours), "", MUTED, MUTED));
        L.add(new Line("Rule: buy order only if it saves more than " + trimNum(c.instaBuySpreadPercent) + "% and fills within "
                + trimNum(Fusion.MAX_FILL_HOURS) + " h.", "", MUTED, MUTED));
        return L;
    }

    private void drawDetail(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        Fusion.Result r = detail;
        Fusion.Plan p = detailPlan;
        button(g, x, y, 54, 16, "< Back", () -> detail = null);
        String title = r.aQty() + "x " + r.a() + " + " + r.bQty() + "x " + r.b() + " > " + r.outQty() + "x " + r.output();
        text(g, trim(title, w - 62), x + 60, y + 4, TEXT);
        double rev = p.revenueChosen;
        String summary = "Total profit " + signed(rev - p.costMix) + "  |  ROI " + String.format("%.1f", p.costMix > 0 ? (rev - p.costMix) / p.costMix * 100 : 0) + "%";
        bevel(g, x, y + 20, w, 18, CARD);
        text(g, trim(summary, w - 12), x + 6, y + 25, rev - p.costMix >= 0 ? GOOD : BAD);

        List<Line> lines = detailLines(r, p);
        int top = y + 42, lineH = 11;
        detailVisible = Math.max(1, (h - (top - y) - 10) / lineH);
        detailTotal = lines.size();
        detailScroll = Math.max(0, Math.min(detailScroll, Math.max(0, detailTotal - detailVisible)));
        bevel(g, x, top - 2, w, detailVisible * lineH + 4, 0xFF17171C);
        for (int i = 0; i < detailVisible && detailScroll + i < detailTotal; i++) {
            Line l = lines.get(detailScroll + i);
            int ly = top + i * lineH + 1;
            int rw = l.right().isEmpty() ? 0 : font.width(l.right()) + 6;
            text(g, trim(l.left(), w - 12 - rw), x + 6, ly, l.lc());
            if (rw > 0) text(g, l.right(), x + w - 6 - font.width(l.right()), ly, l.rc());
        }
        text(g, "Lines " + (detailScroll + 1) + "-" + Math.min(detailTotal, detailScroll + detailVisible) + " of " + detailTotal
                + "  (scroll)   Esc = back", x, y + h - 8, MUTED);
    }

    private static String hours(double hrs) {
        if (Double.isInfinite(hrs) || hrs > 99) return "99+ h";
        if (hrs < 1.0 / 6) return "a few minutes";
        if (hrs < 1) return Math.round(hrs * 60) + " min";
        return String.format("%.1f h", hrs);
    }

    private static String signed(double v) { return (v >= 0 ? "+" : "-") + TrackerHud.coins(Math.abs(v)); }
    private static String signedDiff(double v) { return signed(v); }

    /** "5m", "250k", "1.5b", "12,000,000". Returns null if it isn't a number. */
    static Long parseCoins(String raw) {
        String s = raw.trim().toLowerCase().replace(",", "").replace("_", "").replace(" ", "");
        if (s.isEmpty()) return 0L;
        double mult = 1;
        char last = s.charAt(s.length() - 1);
        if (last == 'k') mult = 1e3; else if (last == 'm') mult = 1e6; else if (last == 'b') mult = 1e9; else if (last == 't') mult = 1e12;
        if (mult != 1) s = s.substring(0, s.length() - 1);
        try {
            double v = Double.parseDouble(s) * mult;
            if (Double.isNaN(v) || v < 0 || v > 9e15) return null;
            return Math.round(v);
        } catch (NumberFormatException e) { return null; }
    }

    private void commitBudget() {
        Long v = parseCoins(budgetText);
        budgetBad = v == null;
        if (v != null && v != AirflowClient.config.budget) { AirflowClient.config.budget = v; AirflowClient.config.save(); scroll = 0; }
    }

    private void drawSettings(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        Config c = AirflowClient.config;
        heading(g, "Settings", "Turn features on or off", x, y);
        int ry = y + 24;
        ry = toggle(g, x, ry, w, "Archfiend Tracker", "Count doubled and deleted drops from chat.", c.trackerEnabled, v -> c.trackerEnabled = v);
        ry = toggle(g, x, ry, w, "Show tracker on screen", "Draw the tracker box on your HUD.", c.hudVisible, v -> c.hudVisible = v);
        ry = toggle(g, x, ry, w, "Fusion Flip List", "Load Bazaar prices and rank fusion flips.", c.fusionEnabled, v -> c.fusionEnabled = v);
        ry = toggle(g, x, ry, w, "Only on Hypixel", "Pause everything when not on Hypixel.", c.onlyOnHypixel, v -> c.onlyOnHypixel = v);
        ry = toggle(g, x, ry, w, "Insta sell fusion outputs", "Off = price outputs as a Sell Offer.", c.sellInstantly, v -> c.sellInstantly = v);
        ry = toggle(g, x, ry, w, "Debug chat logging", "Log doubled/deleted chat lines to latest.log.", c.debugChatLog, v -> c.debugChatLog = v);
        int bw = (w - 6) / 3;
        button(g, x, ry + 2, bw, 18, "Min item: " + TrackerHud.coins(c.minItemValue), this::cycleMinValue);
        button(g, x + bw + 3, ry + 2, bw, 18, "Share: " + Math.round(c.marketShare * 100) + "%", this::cycleShare);
        button(g, x + 2 * (bw + 3), ry + 2, bw, 18, "Min flips/h: " + trimNum(c.minFusionsPerHour), this::cycleMinFlips);
        button(g, x, ry + 24, bw, 18, "Insta-buy if spread <= " + trimNum(c.instaBuySpreadPercent) + "%", this::cycleSpread);
        text(g, trim(AirflowClient.pricing.itemsStatus + "  |  " + AirflowClient.pricing.binStatus, w), x, ry + 48, MUTED);
    }

    private static String trimNum(double v) { return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v); }

    private void cycleShare() {
        Config c = AirflowClient.config;
        double[] presets = {0.05, 0.10, 0.25, 0.50, 1.0};
        double next = presets[0];
        for (double p : presets) if (p > c.marketShare + 1e-9) { next = p; break; }
        c.marketShare = next;
        c.save();
    }

    private void cycleSpread() {
        Config c = AirflowClient.config;
        double[] presets = {0, 1, 2, 3, 5, 10};
        double next = presets[0];
        for (double p : presets) if (p > c.instaBuySpreadPercent + 1e-9) { next = p; break; }
        c.instaBuySpreadPercent = next;
        c.save();
    }

    private void cycleMinFlips() {
        Config c = AirflowClient.config;
        double[] presets = {0.5, 1, 2, 5, 10};
        double next = presets[0];
        for (double p : presets) if (p > c.minFusionsPerHour + 1e-9) { next = p; break; }
        c.minFusionsPerHour = next;
        c.save();
    }

    private void cycleMinValue() {
        Config c = AirflowClient.config;
        long next = MIN_PRESETS[0];
        for (long p : MIN_PRESETS) if (p > c.minItemValue) { next = p; break; }
        c.minItemValue = next;
        c.save();
    }

    // ===================================================================== widgets
    private void heading(GuiGraphicsExtractor g, String title, String sub, int x, int y) {
        text(g, title, x, y, WHITE);
        text(g, trim(sub, Math.max(40, width)), x, y + 11, MUTED);
    }

    private void banner(GuiGraphicsExtractor g, int x, int y, int w, String msg) {
        bevel(g, x, y, w, 20, CARD);
        text(g, trim(msg, w - 12), x + 6, y + 6, TEXT);
    }

    private void categoryTab(GuiGraphicsExtractor g, Tab t, int x, int y, int w, int h) {
        boolean sel = t == tab, hover = over(x, y, w, h);
        if (hover && !sel) g.fill(x, y, x + w, y + h, 0xFF2A2A33);
        // small white arrow like SkyHanni's category list
        int ax = x + 5, ay = y + h / 2 - 3;
        for (int i = 0; i < 4; i++) g.fill(ax + i, ay + i, ax + i + 1, ay + 7 - i, sel ? CYAN : WHITE);
        String label = trim(t.label, w - 24);
        int tx = x + 14 + (w - 14 - font.width(label)) / 2, tyy = y + (h - 8) / 2;
        text(g, label, tx, tyy, sel ? CYAN : (hover ? WHITE : 0xFFD0D0D8));
        if (sel) g.fill(tx, tyy + 9, tx + font.width(label), tyy + 10, CYAN);
        hits.add(new Hit(x, y, w, h, () -> { tab = t; scroll = 0; detail = null; budgetFocus = false; }));
    }

    private void button(GuiGraphicsExtractor g, int x, int y, int w, int h, String label, Runnable action) {
        boolean hov = over(x, y, w, h);
        g.fill(x, y, x + w, y + h, hov ? CYAN : WHITE);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, hov ? 0xFF1E2A30 : BLACK);
        String s = trim(label, w - 6);
        text(g, s, x + (w - font.width(s)) / 2, y + (h - 8) / 2 + 0, WHITE);
        hits.add(new Hit(x, y, w, h, action));
    }

    private void smallButton(GuiGraphicsExtractor g, int x, int y, int w, int h, String label, Runnable action) {
        button(g, x, y, w, h, label, action);
    }

    private void drawSwitch(GuiGraphicsExtractor g, int x, int y, boolean on) {
        g.fill(x, y, x + 12, y + 14, EDGE);
        g.fill(x + 1, y + 1, x + 11, y + 13, on ? ON_IN : OFF_IN);
        g.fill(x + 2, y + 2, x + 10, y + 11, on ? ON : OFF);
    }

    private void compactToggle(GuiGraphicsExtractor g, int x, int y, int w, String label, boolean value, Consumer<Boolean> set) {
        boolean hover = over(x, y, w, 22);
        bevel(g, x, y, w, 22, hover ? HOVER : CARD);
        text(g, trim(label, w - 54), x + 6, y + 7, TEXT);
        String state = value ? "ON" : "OFF";
        text(g, state, x + w - 20 - font.width(state), y + 7, value ? GOOD : BAD);
        drawSwitch(g, x + w - 16, y + 4, value);
        hits.add(new Hit(x, y, w, 22, () -> { set.accept(!value); AirflowClient.config.save(); }));
    }

    private int toggle(GuiGraphicsExtractor g, int x, int y, int w, String label, String desc, boolean value, Consumer<Boolean> set) {
        boolean hover = over(x, y, w, 26);
        bevel(g, x, y, w, 26, hover ? HOVER : CARD);
        text(g, label, x + 7, y + 5, TEXT);
        text(g, trim(desc, w - 70), x + 7, y + 15, MUTED);
        String state = value ? "ON" : "OFF";
        text(g, state, x + w - 24 - font.width(state), y + 9, value ? GOOD : BAD);
        drawSwitch(g, x + w - 20, y + 6, value);
        hits.add(new Hit(x, y, w, 26, () -> { set.accept(!value); AirflowClient.config.save(); }));
        return y + 29;
    }

    // ===================================================================== input
    @Override
    public boolean keyPressed(KeyEvent event) {
        if (budgetFocus) {
            int k = event.key();
            if (event.isEscape() || k == 257 || k == 335) { budgetFocus = false; commitBudget(); return true; }
            if (k == 259) {
                if (!budgetText.isEmpty()) budgetText = budgetText.substring(0, budgetText.length() - 1);
                commitBudget();
            }
            return true; // keep other keys away from the game while typing
        }
        if (event.isEscape() && detail != null) { detail = null; return true; }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (budgetFocus) {
            String ch = event.codepointAsString();
            if (ch.length() == 1 && "0123456789.,kmbtKMBT".indexOf(ch.charAt(0)) >= 0 && budgetText.length() < 14) {
                budgetText += ch;
                commitBudget();
            }
            return true;
        }
        return super.charTyped(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (budgetFocus) { budgetFocus = false; commitBudget(); }
        if (event.button() == 0) {
            for (int i = hits.size() - 1; i >= 0; i--) {
                Hit h = hits.get(i);
                if (event.x() >= h.x && event.x() < h.x + h.w && event.y() >= h.y && event.y() < h.y + h.h) {
                    h.action.run();
                    return true;
                }
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        if ((tab == Tab.FUSION_ORDER || tab == Tab.FUSION_INSTA) && detail != null) {
            detailScroll = Math.max(0, Math.min(detailScroll - 2 * (int) Math.signum(scrollY), Math.max(0, detailTotal - detailVisible)));
            return true;
        }
        if (tab == Tab.FUSION_ORDER || tab == Tab.FUSION_INSTA) {
            scroll = Math.max(0, Math.min(scroll - (int) Math.signum(scrollY), Math.max(0, totalRows - visibleRows)));
            return true;
        }
        return super.mouseScrolled(x, y, scrollX, scrollY);
    }

    // ===================================================================== helpers
    private boolean over(int x, int y, int w, int h) { return mx >= x && mx < x + w && my >= y && my < y + h; }

    /** Flat dark panel with a thin dark outline and a faint inner edge. */
    private void bevel(GuiGraphicsExtractor g, int x, int y, int w, int h, int fill) {
        g.fill(x, y, x + w, y + h, LINE);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, fill);
        g.fill(x + 1, y + 1, x + w - 1, y + 2, 0x14FFFFFF);
    }

    private void text(GuiGraphicsExtractor g, String s, int x, int y, int color) {
        g.text(font, Component.literal(s).getVisualOrderText(), x, y, color, false);
    }

    private String trim(String s, int maxW) {
        if (font.width(s) <= maxW) return s;
        while (s.length() > 1 && font.width(s + "...") > maxW) s = s.substring(0, s.length() - 1);
        return s + "...";
    }

    private static String name(String id) {
        if (id == null) return "?";
        String s = id.startsWith("SHARD_") ? id.substring(6) : id;
        StringBuilder b = new StringBuilder();
        for (String w : s.split("_"))
            if (!w.isEmpty()) b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1).toLowerCase()).append(' ');
        return b.toString().trim();
    }

    private static String coins(long v) { return TrackerHud.coins(v); }
}
