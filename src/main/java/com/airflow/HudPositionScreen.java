package com.airflow;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.List;

/** Drag the tracker box where you want it. Scroll to resize. Esc saves and goes back. */
public final class HudPositionScreen extends Screen {
    private final Screen parent;
    private boolean dragging = false;
    private int offX, offY;

    public HudPositionScreen(Screen parent) {
        super(Component.literal("Move tracker"));
        this.parent = parent;
    }

    @Override public boolean isPauseScreen() { return false; }

    private int boxW(List<String> lines) { return Math.round((TrackerHud.width(font, lines) + 6) * AirflowClient.config.hudScale); }
    private int boxH(List<String> lines) { return Math.round((lines.size() * TrackerHud.LINE + 6) * AirflowClient.config.hudScale); }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        Config c = AirflowClient.config;
        g.fill(0, 0, width, height, 0x66000000);
        List<String> lines = TrackerHud.sampleLines();
        TrackerHud.draw(g, Minecraft.getInstance(), c.hudX, c.hudY, c.hudScale, lines, true);
        int bx = c.hudX - 3, by = c.hudY - 3, bw = boxW(lines), bh = boxH(lines);
        int edge = dragging ? 0xFF55FF55 : 0xFFFFFFFF;
        g.fill(bx - 1, by - 1, bx + bw + 1, by, edge);
        g.fill(bx - 1, by + bh, bx + bw + 1, by + bh + 1, edge);
        g.fill(bx - 1, by, bx, by + bh, edge);
        g.fill(bx + bw, by, bx + bw + 1, by + bh, edge);

        String help1 = "Drag the box to move it";
        String help2 = "Scroll to resize   -   Esc to save and go back";
        g.text(font, Component.literal(help1).getVisualOrderText(), (width - font.width(help1)) / 2, height - 34, 0xFFFFFFFF, true);
        g.text(font, Component.literal(help2).getVisualOrderText(), (width - font.width(help2)) / 2, height - 22, 0xFFBBBBBB, true);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        Config c = AirflowClient.config;
        List<String> lines = TrackerHud.sampleLines();
        double mx = event.x(), my = event.y();
        int bx = c.hudX - 3, by = c.hudY - 3;
        if (event.button() == 0 && mx >= bx && mx < bx + boxW(lines) && my >= by && my < by + boxH(lines)) {
            dragging = true;
            offX = (int) mx - c.hudX;
            offY = (int) my - c.hudY;
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (!dragging) return super.mouseDragged(event, dragX, dragY);
        Config c = AirflowClient.config;
        List<String> lines = TrackerHud.sampleLines();
        int maxX = Math.max(3, width - boxW(lines) + 3), maxY = Math.max(3, height - boxH(lines) + 3);
        c.hudX = Math.max(3, Math.min((int) event.x() - offX, maxX));
        c.hudY = Math.max(3, Math.min((int) event.y() - offY, maxY));
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (dragging) { dragging = false; AirflowClient.config.save(); return true; }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        Config c = AirflowClient.config;
        c.hudScale = Math.max(0.5f, Math.min(3.0f, Math.round((c.hudScale + (float) Math.signum(scrollY) * 0.1f) * 10f) / 10f));
        return true;
    }

    @Override public void removed() { AirflowClient.config.save(); }

    @Override
    public void onClose() {
        AirflowClient.config.save();
        Minecraft.getInstance().gui.setScreen(parent);
    }
}
