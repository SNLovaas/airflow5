package com.airflow;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/** Builds and draws the movable tracker box (top half: doubled, bottom half: deleted). */
public final class TrackerHud {
    public static final int LINE = 10;

    private static List<String> cached = List.of();
    private static long cachedAt = 0;

    private TrackerHud() { }

    /** Lines for the real tracker (rebuilt at most twice a second). */
    public static List<String> lines() {
        long now = System.currentTimeMillis();
        if (now - cachedAt > 500) {
            cachedAt = now;
            Config c = AirflowClient.config;
            Tracker.View v = AirflowClient.tracker.view(c.showTotalMode, AirflowClient.pricing, AirflowClient.bazaar, c.minItemValue);
            cached = build(v, c.showTotalMode, c);
        }
        return cached;
    }

    /** Fake numbers, used while moving the box so you always see the full layout. */
    public static List<String> sampleLines() {
        Config c = AirflowClient.config;
        List<Tracker.Row> up = List.of(
                new Tracker.Row("Sample Item A", 2, 40_000_000, 80_000_000),
                new Tracker.Row("Sample Item B", 1, 12_000_000, 12_000_000));
        List<Tracker.Row> down = List.of(
                new Tracker.Row("Sample Item C", 1, 55_000_000, 55_000_000),
                new Tracker.Row("Sample Item D", 3, 6_000_000, 18_000_000));
        Tracker.View v = new Tracker.View(up, down, 92_000_000, 73_000_000, 0, 0);
        return build(v, c.showTotalMode, c);
    }

    private static List<String> build(Tracker.View v, boolean allTime, Config c) {
        List<String> out = new ArrayList<>();
        out.add("§e§lHigh Class Archfiend Tracker §7(" + (allTime ? "All time" : "Session") + ")");
        out.add("§a§lItems Doubled");
        rows(out, v.doubled(), "§a+", c.maxRows, v.hiddenDoubled());
        out.add("§7Gained: §a+" + coins(v.gained()));
        out.add(" ");
        out.add("§c§lItems Deleted");
        rows(out, v.deleted(), "§c-", c.maxRows, v.hiddenDeleted());
        out.add("§7Lost: §c-" + coins(v.lost()));
        out.add(" ");
        double p = v.profit();
        out.add("§6§lTotal " + (p >= 0 ? "Profit: §a+" : "Loss: §c-") + coins(Math.abs(p)));
        out.add("§8Only items worth " + coins(c.minItemValue) + "+ each");
        return out;
    }

    private static void rows(List<String> out, List<Tracker.Row> rows, String sign, int max, int hidden) {
        if (rows.isEmpty()) out.add(" §8Nothing yet");
        for (int i = 0; i < rows.size() && i < max; i++) {
            Tracker.Row r = rows.get(i);
            out.add(" §7" + r.qty() + "x §f" + r.name() + " §8| " + sign + coins(r.value()));
        }
        if (rows.size() > max) out.add(" §8+" + (rows.size() - max) + " more");
    }

    public static String coins(double v) {
        double a = Math.abs(v);
        String sign = v < 0 ? "-" : "";
        if (a >= 1_000_000_000d) return sign + String.format("%.2fB", a / 1e9);
        if (a >= 1_000_000d) return sign + String.format("%.2fM", a / 1e6);
        if (a >= 1_000d) return sign + String.format("%.1fk", a / 1e3);
        return sign + Math.round(a);
    }

    public static int width(Font font, List<String> lines) {
        int w = 0;
        for (String s : lines) w = Math.max(w, font.width(s));
        return w;
    }

    /** Draws the box with its top-left corner at (x, y) in GUI pixels. */
    public static void draw(GuiGraphicsExtractor g, Minecraft mc, int x, int y, float scale, List<String> lines, boolean background) {
        Font font = mc.font;
        int w = width(font, lines), h = lines.size() * LINE;
        var pose = g.pose();
        pose.pushMatrix();
        pose.translate((float) x, (float) y);
        pose.scale(scale, scale);
        if (background) g.fill(-3, -3, w + 3, h + 3, 0x90000000);
        for (int i = 0; i < lines.size(); i++) {
            g.text(font, Component.literal(lines.get(i)).getVisualOrderText(), 0, i * LINE, 0xFFFFFFFF, true);
        }
        pose.popMatrix();
    }

    /** Called every frame by the HUD element. */
    public static void render(GuiGraphicsExtractor g) {
        Config c = AirflowClient.config;
        Minecraft mc = Minecraft.getInstance();
        if (!c.trackerEnabled || !c.hudVisible || !AirflowClient.active(mc)) return;
        draw(g, mc, c.hudX, c.hudY, c.hudScale, lines(), true);
    }
}
