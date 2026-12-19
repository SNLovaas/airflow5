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
        TRACKER("Archfiend"), FUSION("Fusion Flips"), FORGE("Forge Flips"), ORDERS("Order Alerts"), HELPERS("Helpers"), SETTINGS("Settings");
        final String label;
        Tab(String l) { label = l; }
    }

    private record Hit(int x, int y, int w, int h, Runnable action) { }

    private static Tab tab = Tab.TRACKER;
    private static int scroll = 0;

    // Fusion tab state: budget text box and the opened flip (detail page)
    private static String focusId = null, fieldText = "";     // which text box is being typed in
    private static boolean fieldBad = false;
    private float uiScale = 1f;
    private static Fusion.Result detail = null;
    private static Fusion.Plan detailPlan = null;
    private static Forge.Result forgeDetail = null;
    private static int detailScroll = 0, detailVisible = 1, detailTotal = 0;

    private record Line(String left, String right, int lc, int rc, String[] cols) {
        Line(String left, String right, int lc, int rc) { this(left, right, lc, rc, null); }
    }

    private final List<Hit> hits = new ArrayList<>();
    private int mx, my;
    private int visibleRows = 1, totalRows = 0;

    public AirflowScreen() { super(Component.literal("Airflow")); }

    @Override public boolean isPauseScreen() { return false; }

    // ===================================================================== render
    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        hits.clear();
        boolean big = (detail != null && tab == Tab.FUSION) || (forgeDetail != null && tab == Tab.FORGE);
        // The flip detail page fills the screen and is drawn bigger so it is easy to read.
        uiScale = big ? Math.max(0.5f, Math.min(1.5f, Math.min(width / 800f, height / 480f))) : 1f;
        mx = (int) (mouseX / uiScale); my = (int) (mouseY / uiScale);
        g.fill(0, 0, width, height, DIM);
        if (big) {
            var pose = g.pose();
            pose.pushMatrix();
            pose.scale(uiScale, uiScale);
            if (tab == Tab.FORGE) drawForgeDetail(g, (int) (width / uiScale), (int) (height / uiScale));
            else drawDetailPage(g, (int) (width / uiScale), (int) (height / uiScale));
            pose.popMatrix();
            return;
        }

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
            case FUSION -> drawFusion(g, cx, cy, cw, ch);
            case FORGE -> drawForge(g, cx, cy, cw, ch);
            case ORDERS -> drawOrders(g, cx, cy, cw, ch);
            case HELPERS -> drawHelpers(g, cx, cy, cw, ch);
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

    private void drawFusion(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        Config c = AirflowClient.config;
        boolean order = c.fusionBuyOrders;
        Fusion.BuyMode mode = order ? Fusion.BuyMode.BUY_ORDER : Fusion.BuyMode.INSTA_BUY;
        text(g, "Best Fusion Flips", x, y, WHITE);
        text(g, trim("Ranked by profit per fusion hour, favoring faster-selling results. Click a flip for details.", w), x, y + 11, MUTED);
        if (!c.fusionEnabled) { banner(g, x, y + 26, w, "Fusion list is turned off. Enable it in Settings."); return; }

        // Controls: budget box, chain length, sell mode, refresh
        int cy = y + 24;
        text(g, "Budget", x, cy + 5, TEXT);
        field(g, "budget", x + 38, cy, 64, c.budget > 0 ? TrackerHud.coins(c.budget) : "No limit", c.budget > 0);
        int cx2 = x + 38 + 64 + 4;
        button(g, cx2, cy, 54, 18, "Chain: " + c.maxChain, () -> { c.maxChain = c.maxChain % 4 + 1; c.save(); scroll = 0; });
        button(g, cx2 + 58, cy, 70, 18, order ? "Buy: Order" : "Buy: Insta", () -> { c.fusionBuyOrders = !c.fusionBuyOrders; c.save(); scroll = 0; });
        button(g, cx2 + 132, cy, 70, 18, c.sellInstantly ? "Sell: Insta" : "Sell: Offer", () -> { c.sellInstantly = !c.sellInstantly; c.save(); scroll = 0; });
        int top = cy + 22;
        text(g, trim(("budget".equals(focusId) ? "Total coins to spend, e.g. 200m. Enter to confirm.  " : "")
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
        focusId = null;
    }

    // ===================================================================== detail page
    private List<Line> detailLines(Fusion.Result r, Fusion.Plan p) {
        Config c = AirflowClient.config;
        int HEAD = WHITE, GOLD = 0xFFFFAA00;
        List<Line> L = new ArrayList<>();
        L.add(new Line((c.budget > 0 ? "Budget plan: " : "Plan for one hour: ") + String.format("%,d", p.fusions) + " fusion" + (p.fusions == 1 ? "" : "s")
                + " = " + String.format("%,d", p.totalOut) + "x " + p.output, "", TEXT, MUTED));
        if (c.budget > 0) L.add(new Line("Total paid " + TrackerHud.coins(p.costMix) + " of " + TrackerHud.coins(c.budget) + " budget ("
                + String.format("%.1f", p.costMix / c.budget * 100) + "%)", r.hoursForPlan() > 0 ? "fusing time: ~" + hours(r.hoursForPlan()) : "", GOOD, MUTED));
        L.add(new Line("Fusion rate limited by: " + r.limit() + String.format("  (~%.1f fusions/h)", r.fusionsPerHour()), "", MUTED, MUTED));
        L.add(new Line("Profit per hour counts fusion time only. Sale speed (" + String.format("~%.1f", r.sellFph()) + " fusions/h of output sell) only nudges the ranking.", "", MUTED, MUTED));
        L.add(new Line(p.depth > 1 ? "Chain of " + p.depth + " fusion steps: some inputs are fused from cheaper shards first."
                : "Single step: buy both inputs, fuse once.", "", MUTED, MUTED));
        L.add(new Line("Fusion order (do the top ones first)", "", HEAD, HEAD));
        for (int i = 0; i < p.steps.size(); i++) L.add(new Line((i + 1) + ". " + p.steps.get(i), "", TEXT, TEXT));
        L.add(new Line("", "", TEXT, TEXT));
        L.add(new Line("Shopping list: buy order or insta buy?", "", HEAD, HEAD));
        L.add(new Line("Shard", "Use", MUTED, MUTED, new String[]{"Buy order", "Insta avg", "Spread", "Sold/h", "Fill"}));
        for (Fusion.Mat m : p.mats) {
            L.add(new Line(String.format("%,d", m.qty()) + "x " + m.name(), m.useOrder() ? "BUY ORDER" : "INSTA BUY", TEXT, m.useOrder() ? GOOD : GOLD,
                    new String[]{TrackerHud.coins(m.order()), TrackerHud.coins(m.insta()) + (m.thin() ? "!" : ""), String.format("+%.1f%%", m.spreadPct()),
                            TrackerHud.coins(m.sellVol()), hoursShort(m.fillHours())}));
        }
        L.add(new Line("Sold/h = how many players insta sell this shard per hour (fills your buy order). ! = not enough listed, price climbs.", "", MUTED, MUTED));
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
        L.add(new Line("Rule: buy order only if the spread is over " + trimNum(c.instaBuySpreadPercent) + "% and it fills within "
                + trimNum(Fusion.MAX_FILL_HOURS) + " h.", "", MUTED, MUTED));
        return L;
    }

    private record Stat(String label, String value, int color) { }

    private void drawDetailPage(GuiGraphicsExtractor g, int lw, int lh) {
        Fusion.Result r = detail;
        Fusion.Plan p = detailPlan;
        Config c = AirflowClient.config;
        double profit = p.profit();
        drawPage(g, lw, lh, () -> detail = null,
                r.aQty() + "x " + r.a() + " + " + r.bQty() + "x " + r.b() + "  >  " + r.outQty() + "x " + r.output(),
                new Stat[]{
                        new Stat("Total paid", TrackerHud.coins(p.costMix) + (c.budget > 0 ? " (" + Math.round(p.costMix / c.budget * 100) + "%)" : ""), WHITE),
                        new Stat("Total profit", signed(profit), profit >= 0 ? GOOD : BAD),
                        new Stat("ROI", String.format("%.1f%%", p.costMix > 0 ? profit / p.costMix * 100 : 0), profit >= 0 ? GOOD : BAD),
                        new Stat("Profit per hour", signed(r.profitPerHour()), r.profitPerHour() >= 0 ? GOOD : BAD)},
                detailLines(r, p));
    }

    /** Full-screen detail page: title, four stat boxes and a scrolling list of lines. */
    private void drawPage(GuiGraphicsExtractor g, int lw, int lh, Runnable back, String title, Stat[] stats, List<Line> lines) {
        int ww = Math.min(lw - 12, 900), wh = lh - 12, wx = (lw - ww) / 2, wy = (lh - wh) / 2;
        bevel(g, wx, wy, ww, wh, FILL);
        bevel(g, wx + 4, wy + 4, ww - 8, 20, PANEL);
        button(g, wx + 6, wy + 6, 56, 16, "< Back", back);
        text(g, trim(title, ww - 80), wx + 70, wy + 10, WHITE);

        int sy = wy + 28, gap = 3, sw = (ww - 8 - 3 * gap) / 4;
        for (int i = 0; i < stats.length; i++) statBox(g, wx + 4 + i * (sw + gap), sy, sw, stats[i].label(), stats[i].value(), stats[i].color());

        int bx = wx + 4, by = sy + 30, bw = ww - 8, lineH = 11;
        int bodyH = wy + wh - 16 - by;
        detailVisible = Math.max(1, (bodyH - 4) / lineH);
        detailTotal = lines.size();
        detailScroll = Math.max(0, Math.min(detailScroll, Math.max(0, detailTotal - detailVisible)));
        bevel(g, bx, by, bw, detailVisible * lineH + 6, 0xFF17171C);
        double[] frac = {0.46, 0.57, 0.66, 0.76, 0.85};
        for (int i = 0; i < detailVisible && detailScroll + i < detailTotal; i++) {
            Line l = lines.get(detailScroll + i);
            int ly = by + 4 + i * lineH;
            if (l.cols() != null) {
                text(g, trim(l.left(), (int) (bw * 0.30)), bx + 6, ly, l.lc());
                for (int k = 0; k < l.cols().length; k++) {
                    String cell = l.cols()[k];
                    text(g, cell, bx + (int) (bw * frac[k]) - font.width(cell), ly, l.lc() == MUTED ? MUTED : TEXT);
                }
                text(g, l.right(), bx + bw - 6 - font.width(l.right()), ly, l.rc());
                continue;
            }
            int rw = l.right().isEmpty() ? 0 : font.width(l.right()) + 6;
            text(g, trim(l.left(), bw - 12 - rw), bx + 6, ly, l.lc());
            if (rw > 0) text(g, l.right(), bx + bw - 6 - font.width(l.right()), ly, l.rc());
        }
        text(g, "Lines " + (detailScroll + 1) + "-" + Math.min(detailTotal, detailScroll + detailVisible) + " of " + detailTotal
                + "   Scroll with the mouse wheel   Esc = back", wx + 6, wy + wh - 12, MUTED);
    }

    // ===================================================================== forge
    private void drawForge(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        Config c = AirflowClient.config;
        Forge fo = AirflowClient.forge;
        text(g, "Best Forge Flips", x, y, WHITE);
        text(g, trim("Profit per slot-hour from the forge time alone. Click a flip for details.", w), x, y + 11, MUTED);
        if (!c.forgeEnabled) { banner(g, x, y + 26, w, "Forge list is turned off. Enable it in Settings."); return; }
        int cy = y + 24;
        int bw = (w - 12) / 4;
        button(g, x, cy, bw, 18, c.forgeBuyOrders ? "Buy: Order" : "Buy: Insta", () -> { c.forgeBuyOrders = !c.forgeBuyOrders; c.save(); scroll = 0; });
        button(g, x + (bw + 4), cy, bw, 18, c.forgeSellInstantly ? "Sell: Insta" : "Sell: Offer", () -> { c.forgeSellInstantly = !c.forgeSellInstantly; c.save(); scroll = 0; });
        button(g, x + 2 * (bw + 4), cy, bw, 18, "Slots: " + c.forgeSlots, () -> { c.forgeSlots = c.forgeSlots >= 7 ? 2 : c.forgeSlots + 1; c.save(); scroll = 0; });
        button(g, x + 3 * (bw + 4), cy, bw, 18, "Quick: " + c.quickForgePercent + "%", () -> {
            c.quickForgePercent = c.quickForgePercent >= 30 ? 0 : c.quickForgePercent + 5; c.save(); scroll = 0; });
        int top = cy + 22;
        text(g, trim("Ingredients: " + (c.forgeBuyOrders ? "buy orders" : "insta buy") + "  Sell: " + (c.forgeSellInstantly ? "insta sell" : "sell offer")
                + "  Tax " + trimNum(c.bazaarTaxPercent) + "%  " + c.forgeSlots + " slots", w), x, top, MUTED);
        top += 13;
        List<Forge.Result> res = fo.results();
        totalRows = res.size();
        int rowH = 34;
        visibleRows = Math.max(1, (h - (top - y) - 12) / rowH);
        scroll = Math.max(0, Math.min(scroll, Math.max(0, totalRows - visibleRows)));
        if (res.isEmpty()) {
            banner(g, x, top, w, !fo.ready() ? fo.status : (AirflowClient.bazaar.lastUpdate() == 0 ? "Waiting for Bazaar prices..." : "No profitable forge flips right now."));
            text(g, trim(fo.status, w), x, top + 26, MUTED);
            return;
        }
        for (int i = 0; i < visibleRows && scroll + i < totalRows; i++) {
            Forge.Result r = res.get(scroll + i);
            int ry = top + i * rowH;
            bevel(g, x, ry, w, rowH - 3, over(x, ry, w, rowH - 3) ? HOVER : CARD);
            String perHour = "+" + TrackerHud.coins(r.perHourSlot()) + "/h";
            int pw = font.width(perHour);
            text(g, trim((scroll + i + 1) + ". " + (r.count() > 1 ? r.count() + "x " : "") + r.name(), w - pw - 20), x + 7, ry + 5, TEXT);
            text(g, perHour, x + w - 7 - pw, ry + 5, GOOD);
            text(g, trim("Cost " + TrackerHud.coins(r.cost() + r.coins()) + "  Sells " + TrackerHud.coins(r.revenue()) + "  Profit +" + TrackerHud.coins(r.profit())
                    + "  ROI " + String.format("%.0f", r.roi()) + "%  Time " + duration(r.effSeconds()), w - 14), x + 7, ry + 17, MUTED);
            hits.add(new Hit(x, ry, w, rowH - 3, () -> { forgeDetail = r; detailScroll = 0; focusId = null; }));
        }
        text(g, trim("Showing " + (scroll + 1) + "-" + Math.min(totalRows, scroll + visibleRows) + " of " + totalRows + "  (scroll)  per slot  " + fo.status, w), x, y + h - 8, MUTED);
    }

    private void drawForgeDetail(GuiGraphicsExtractor g, int lw, int lh) {
        Forge.Result r = forgeDetail;
        Config c = AirflowClient.config;
        List<Line> L = new ArrayList<>();
        int HEAD = WHITE;
        L.add(new Line("Ingredients for one craft (" + (c.forgeBuyOrders ? "buy orders" : "insta buy") + ")", "", HEAD, HEAD));
        L.add(new Line("Item", "Source", MUTED, MUTED, new String[]{"Qty", "Each", "Total", "", ""}));
        for (Forge.Input in : r.inputs()) {
            L.add(new Line(in.name(), in.bazaar() ? "Bazaar" : "Lowest BIN", TEXT, MUTED,
                    new String[]{trimNum(in.qty()), TrackerHud.coins(in.unit()), TrackerHud.coins(in.total()), "", ""}));
        }
        if (r.coins() > 0) L.add(new Line("Coins to start the forge", TrackerHud.coins(r.coins()), TEXT, TEXT));
        L.add(new Line("", "", TEXT, TEXT));
        L.add(new Line("Result", "", HEAD, HEAD));
        L.add(new Line((r.count() > 1 ? r.count() + "x " : "") + r.name() + (r.outBazaar() ? " sold on the Bazaar" : " sold on the Auction House (lowest BIN, fees included)"),
                TrackerHud.coins(r.revenue()) + (r.outBazaar() ? " after " + trimNum(c.bazaarTaxPercent) + "% tax" : ""), TEXT, TEXT));
        L.add(new Line("Forge time " + duration(r.seconds()) + (r.effSeconds() < r.seconds() ? ", " + duration(r.effSeconds()) + " with Quick Forge " + c.quickForgePercent + "%" : ""),
                "", MUTED, MUTED));
        L.add(new Line(c.forgeSlots + " slots running this recipe: " + signed(r.perHourAll()) + " per hour", "", MUTED, MUTED));
        L.add(new Line("Players insta buy about " + TrackerHud.coins(r.demandPerHour() / Math.max(0.05, c.marketShare)) + " per hour; you are assumed to get "
                + Math.round(c.marketShare * 100) + "% of that. Low demand lowers the ranking, not the profit per hour.", "", MUTED, MUTED));
        L.add(new Line("Hotm or collection requirements for a recipe are not checked here.", "", MUTED, MUTED));
        drawPage(g, lw, lh, () -> forgeDetail = null, (r.count() > 1 ? r.count() + "x " : "") + r.name(),
                new Stat[]{
                        new Stat("Cost per craft", TrackerHud.coins(r.cost() + r.coins()), WHITE),
                        new Stat("Profit per craft", signed(r.profit()), GOOD),
                        new Stat("ROI", String.format("%.1f%%", r.roi()), GOOD),
                        new Stat("Profit per slot-hour", signed(r.perHourSlot()), GOOD)}, L);
    }

    private static String duration(double sec) {
        if (sec < 3600) return Math.round(sec / 60) + "m";
        long m = Math.round(sec / 60);
        return m % 60 == 0 ? (m / 60) + "h" : (m / 60) + "h " + (m % 60) + "m";
    }

    private void statBox(GuiGraphicsExtractor g, int x, int y, int w, String label, String value, int color) {
        bevel(g, x, y, w, 26, CARD);
        text(g, label, x + 5, y + 4, MUTED);
        text(g, trim(value, w - 8), x + 5, y + 15, color);
    }

    private static String hoursShort(double hrs) {
        if (Double.isInfinite(hrs) || hrs > 99) return "99h+";
        if (hrs < 1.0 / 6) return "<10m";
        if (hrs < 1) return Math.round(hrs * 60) + "m";
        return String.format("%.1fh", hrs);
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

    // ===================================================================== text boxes
    private static String initialText(String id) {
        Config c = AirflowClient.config;
        return switch (id) {
            case "budget" -> c.budget > 0 ? String.valueOf(c.budget) : "";
            case "tax" -> trimNum(c.bazaarTaxPercent);
            default -> trimNum(Math.round(c.marketShare * 1000) / 10.0);
        };
    }

    private static void openField(String id) { focusId = id; fieldBad = false; fieldText = initialText(id); }

    private void field(GuiGraphicsExtractor g, String id, int x, int y, int w, String idle, boolean idleBright) {
        boolean f = id.equals(focusId);
        g.fill(x, y, x + w, y + 18, f ? (fieldBad ? OFF : CYAN) : 0xFF55555F);
        g.fill(x + 1, y + 1, x + w - 1, y + 17, 0xFF101010);
        String shown = f ? fieldText + ((System.currentTimeMillis() / 500) % 2 == 0 ? "_" : "") : idle;
        text(g, trim(shown, w - 8), x + 4, y + 5, f || idleBright ? WHITE : 0xFF888888);
        hits.add(new Hit(x, y, w, 18, () -> openField(id)));
    }

    /** Applies what is typed. Called after every key, so the list updates while you type. */
    private void commitField() {
        if (focusId == null) return;
        Config c = AirflowClient.config;
        if (focusId.equals("budget")) {
            Long v = parseCoins(fieldText);
            fieldBad = v == null;
            if (v != null && v != c.budget) { c.budget = v; c.save(); scroll = 0; }
            return;
        }
        Double v = parsePercent(fieldText);
        fieldBad = v == null || (focusId.equals("share") && v < 0.1);
        if (fieldBad) return;
        if (focusId.equals("tax")) c.bazaarTaxPercent = v; else c.marketShare = v / 100.0;
        c.save();
    }

    /** "1", "1.25", "1,5" as a percent between 0 and 100; null if it isn't one. */
    static Double parsePercent(String raw) {
        String s = raw.trim().replace(',', '.');
        if (s.isEmpty()) return null;
        try {
            double v = Double.parseDouble(s);
            return Double.isNaN(v) || v < 0 || v > 100 ? null : v;
        } catch (NumberFormatException e) { return null; }
    }

    private void drawOrders(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        Config c = AirflowClient.config;
        OrderWatch ow = AirflowClient.orders;
        heading(g, "Bazaar Order Alerts", "Chat reminder when a Sell Offer is undercut or a Buy Order is overcut", x, y);
        int half = (w - 6) / 2, ty = y + 24;
        compactToggle(g, x, ty, half, "Order alerts", c.orderAlerts, v -> c.orderAlerts = v);
        int bw3 = (half - 4) / 2;
        button(g, x + half + 6, ty + 2, bw3, 18, "Test alert", () -> AirflowClient.orders.testAlert());
        button(g, x + half + 6 + bw3 + 4, ty + 2, bw3, 18, "Repeat: " + (c.orderAlertRepeatMin == 0 ? "once" : c.orderAlertRepeatMin + " min"), this::cycleRepeat);
        ty += 28;
        text(g, trim(ow.status, w), x, ty, MUTED);
        ty += 13;
        List<OrderWatch.Tracked> list = ow.orders();
        totalRows = list.size();
        int rowH = 27;
        visibleRows = Math.max(1, (y + h - ty - 22) / rowH);
        scroll = Math.max(0, Math.min(scroll, Math.max(0, totalRows - visibleRows)));
        if (list.isEmpty()) {
            banner(g, x, ty, w, "No orders known yet. Open /bz, then Manage Orders, once.");
            text(g, trim("New orders you place are picked up from chat automatically.", w), x, ty + 26, MUTED);
            return;
        }
        for (int i = 0; i < visibleRows && scroll + i < totalRows; i++) {
            OrderWatch.Tracked t = list.get(scroll + i);
            int ry = ty + i * rowH;
            bevel(g, x, ry, w, rowH - 3, CARD);
            String status = !t.known() ? (t.checked ? "no price found" : "waiting for prices") : (t.outbid ? (t.buy ? "OVERCUT" : "UNDERCUT") : "on top");
            int sc = !t.known() ? MUTED : (t.outbid ? BAD : GOOD);
            text(g, trim((t.buy ? "BUY  " : "SELL ") + String.format("%,d", t.amount) + "x " + t.name, w - font.width(status) - 20), x + 7, ry + 4, TEXT);
            text(g, status, x + w - 7 - font.width(status), ry + 4, sc);
            text(g, trim("Yours " + String.format("%,.1f", t.price) + (t.known() ? "   Best " + String.format("%,.1f", t.best)
                    + (t.outbid ? "   Relist at " + String.format("%,.1f", t.suggested()) : "") : ""), w - 14), x + 7, ry + 14, MUTED);
        }
        text(g, trim("Showing " + (scroll + 1) + "-" + Math.min(totalRows, scroll + visibleRows) + " of " + totalRows
                + "  (scroll)   Prices refresh every 20 s while you have orders", w), x, y + h - 8, MUTED);
    }

    private void drawHelpers(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        Config c = AirflowClient.config;
        heading(g, "Helpers", "Guild shout party invites and deployable alerts", x, y);
        int half = (w - 6) / 2, ty = y + 26;
        text(g, "Guild shout", x, ty, WHITE);
        ty += 12;
        compactToggle(g, x, ty, half, "Auto party invite", c.guildShoutEnabled, v -> c.guildShoutEnabled = v);
        button(g, x + half + 6, ty + 2, half, 18, "Invite first " + c.guildShoutInvites, () -> { c.guildShoutInvites = c.guildShoutInvites % 5 + 1; c.save(); });
        ty += 26;
        text(g, trim("Write \"" + c.guildShoutTrigger + "\" in guild chat. The first people to say \"me\" get /p. Stops when the mineshaft collapses.", w), x, ty, MUTED);
        text(g, trim(AirflowClient.guild.status, w), x, ty + 11, CYAN);
        ty += 30;
        text(g, "Deployable alert", x, ty, WHITE);
        ty += 12;
        compactToggle(g, x, ty, half, "Warn before it ends", c.deployableAlert, v -> c.deployableAlert = v);
        compactToggle(g, x + half + 6, ty, half, "Ding sound", c.deployableSound, v -> c.deployableSound = v);
        ty += 26;
        int bw = (w - 6) / 2;
        button(g, x, ty, bw, 18, "Warn " + c.deployableLeadSeconds + " s before", () -> {
            int[] p = {1, 2, 3, 5, 10}; int n = p[0]; for (int v : p) if (v > c.deployableLeadSeconds) { n = v; break; } c.deployableLeadSeconds = n; c.save(); });
        button(g, x + bw + 6, ty, bw, 18, "Test popup", () -> AirflowClient.deployables.testPopup(AirflowClient::ding));
        ty += 24;
        text(g, trim("Only deployables you placed yourself count: orbs, lanterns, umberella, black hole, will-o'-wisp, flares.", w), x, ty, MUTED);
        ty += 11;
        List<DeployableWatch.Tracked> list = AirflowClient.deployables.tracked();
        if (list.isEmpty()) text(g, "Nothing tracked right now.", x, ty, MUTED);
        for (int i = 0; i < list.size() && ty + 11 * i < y + h - 4; i++) {
            DeployableWatch.Tracked t = list.get(i);
            text(g, trim(t.label + (t.flare ? " (timer)" : "") + ": " + t.secondsLeft(System.currentTimeMillis()) + " s left", w), x, ty + 11 * i, GOOD);
        }
    }

    private void cycleRepeat() {
        Config c = AirflowClient.config;
        int[] presets = {0, 1, 2, 5, 10};
        int next = presets[0];
        for (int p : presets) if (p > c.orderAlertRepeatMin) { next = p; break; }
        c.orderAlertRepeatMin = next;
        c.save();
    }

    private void drawSettings(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        Config c = AirflowClient.config;
        heading(g, "Settings", "Turn features on or off and tune the fusion list", x, y);
        int half = (w - 6) / 2, ty = y + 24;
        compactToggle(g, x, ty, half, "Archfiend Tracker", c.trackerEnabled, v -> c.trackerEnabled = v);
        compactToggle(g, x + half + 6, ty, half, "Show on screen", c.hudVisible, v -> c.hudVisible = v);
        ty += 26;
        compactToggle(g, x, ty, half, "Fusion Flip List", c.fusionEnabled, v -> c.fusionEnabled = v);
        compactToggle(g, x + half + 6, ty, half, "Only on Hypixel", c.onlyOnHypixel, v -> c.onlyOnHypixel = v);
        ty += 26;
        compactToggle(g, x, ty, half, "Sell as Offer", !c.sellInstantly, v -> c.sellInstantly = !v);
        compactToggle(g, x + half + 6, ty, half, "Debug chat log", c.debugChatLog, v -> c.debugChatLog = v);
        ty += 26;
        compactToggle(g, x, ty, half, "Forge Flip List", c.forgeEnabled, v -> c.forgeEnabled = v);
        compactToggle(g, x + half + 6, ty, half, "Forge sell as Offer", !c.forgeSellInstantly, v -> c.forgeSellInstantly = !v);
        ty += 30;

        text(g, "Bazaar and market", x, ty, WHITE);
        ty += 12;
        text(g, "Tax %", x, ty + 5, TEXT);
        field(g, "tax", x + 34, ty, 46, trimNum(c.bazaarTaxPercent) + "%", true);
        text(g, "Market share %", x + half + 6, ty + 5, TEXT);
        field(g, "share", x + half + 6 + 80, ty, 46, trimNum(Math.round(c.marketShare * 1000) / 10.0) + "%", true);
        ty += 22;
        text(g, trim("Tax: taken when you sell. 1.25% base, 1% with the Community Shop upgrades.", w), x, ty, MUTED);
        text(g, trim("Share: your part of the Bazaar's hourly trades. 10% = you get 100 of 1,000 trades/h.", w), x, ty + 11, MUTED);
        ty += 26;
        int bw = (w - 6) / 3;
        button(g, x, ty, bw, 18, "Min item: " + TrackerHud.coins(c.minItemValue), this::cycleMinValue);
        button(g, x + bw + 3, ty, bw, 18, "Min flips/h: " + trimNum(c.minFusionsPerHour), this::cycleMinFlips);
        button(g, x + 2 * (bw + 3), ty, bw, 18, "Insta if <= " + trimNum(c.instaBuySpreadPercent) + "%", this::cycleSpread);
        text(g, trim("Insta if: buy a shard instantly when a buy order would save less than this spread.", w), x, ty + 22, MUTED);
        text(g, trim(AirflowClient.pricing.itemsStatus + "  |  " + AirflowClient.pricing.binStatus, w), x, ty + 34, MUTED);
    }

    private static String trimNum(double v) { return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v); }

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
        hits.add(new Hit(x, y, w, h, () -> { tab = t; scroll = 0; detail = null; forgeDetail = null; focusId = null; }));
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
        if (focusId != null) {
            int k = event.key();
            if (event.isEscape() || k == 257 || k == 335) { commitField(); focusId = null; return true; }
            if (k == 259) {
                if (!fieldText.isEmpty()) fieldText = fieldText.substring(0, fieldText.length() - 1);
                commitField();
            }
            return true; // keep other keys away from the game while typing
        }
        if (event.isEscape() && (detail != null || forgeDetail != null)) { detail = null; forgeDetail = null; return true; }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (focusId != null) {
            String ch = event.codepointAsString();
            String allowed = focusId.equals("budget") ? "0123456789.,kmbtKMBT" : "0123456789.,";
            if (ch.length() == 1 && allowed.indexOf(ch.charAt(0)) >= 0 && fieldText.length() < 14) {
                fieldText += ch;
                commitField();
            }
            return true;
        }
        return super.charTyped(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (focusId != null) { commitField(); focusId = null; }
        if (event.button() == 0) {
            for (int i = hits.size() - 1; i >= 0; i--) {
                Hit h = hits.get(i);
                double ex = event.x() / uiScale, ey = event.y() / uiScale;
                if (ex >= h.x && ex < h.x + h.w && ey >= h.y && ey < h.y + h.h) {
                    h.action.run();
                    return true;
                }
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        if ((tab == Tab.FUSION && detail != null) || (tab == Tab.FORGE && forgeDetail != null)) {
            detailScroll = Math.max(0, Math.min(detailScroll - 2 * (int) Math.signum(scrollY), Math.max(0, detailTotal - detailVisible)));
            return true;
        }
        if (tab == Tab.FUSION || tab == Tab.FORGE || tab == Tab.ORDERS) {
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
