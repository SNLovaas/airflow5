package com.airflow;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AirflowClient implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("airflow");

    public static Config config;
    public static Tracker tracker;
    public static Bazaar bazaar;
    public static Fusion fusion;
    public static Forge forge;
    public static Pricing pricing;
    public static OrderWatch orders;
    public static GuildShout guild;
    public static DeployableWatch deployables;

    /** 0 = nothing, 1 = open the menu, 2 = open the move-tracker screen. */
    private static volatile int openRequest = 0;
    private long nextBazaar = 0, nextBins = 0, nextItems = 0, lastChecked = 0;

    @Override
    public void onInitializeClient() {
        config = Config.load();
        tracker = new Tracker(config);
        bazaar = new Bazaar();
        fusion = new Fusion();
        pricing = new Pricing();
        orders = new OrderWatch();
        guild = new GuildShout();
        deployables = new DeployableWatch();
        forge = new Forge();
        fusion.load(config);
        forge.load();

        // /airflow opens the menu, /airflow move opens the tracker position screen.
        // The screen is opened on the next tick because the chat screen closes right after a command runs.
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) ->
                dispatcher.register(ClientCommands.literal("airflow")
                        .executes(ctx -> { openRequest = 1; return 1; })
                        .then(ClientCommands.literal("move").executes(ctx -> { openRequest = 2; return 1; }))));

        // The movable tracker box on screen.
        HudElementRegistry.attachElementBefore(VanillaHudElements.SLEEP,
                Identifier.fromNamespaceAndPath("airflow", "tracker"),
                (graphics, deltaTracker) -> { TrackerHud.render(graphics); renderPopup(graphics); });

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            int req = openRequest;
            if (req != 0) {
                openRequest = 0;
                if (req == 1) mc.gui.setScreen(new AirflowScreen());
                else mc.gui.setScreen(new HudPositionScreen(null));
            }
            refreshData(mc);
            if (config.orderAlerts && active(mc) && mc.player != null && bazaar.lastUpdate() != lastChecked && orders.count() > 0) {
                lastChecked = bazaar.lastUpdate();
                orders.check(bazaar.prices(), pricing, config);
            }
            if (config.fusionEnabled) { fusion.maybeRefresh(config); fusion.update(bazaar, config); }
            if (config.forgeEnabled && active(mc)) forge.update(bazaar, pricing, config);
            if (config.deployableAlert && active(mc) && mc.player != null && mc.level != null) {
                List<DeployableWatch.Stand> stands = new ArrayList<>();
                if (deployables.wantsScan()) {
                    for (Entity e : mc.level.entitiesForRendering())
                        if (e instanceof ArmorStand) stands.add(new DeployableWatch.Stand(e.getId(), e.getName().getString(), mc.player.distanceToSqr(e)));
                }
                deployables.tick(stands, config, AirflowClient::ding);
            }
        });

        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (overlay || !active(Minecraft.getInstance())) return;
            String plain = message.getString();
            tracker.onChat(plain);
            if (config.orderAlerts) orders.onChat(plain);
            Minecraft mc = Minecraft.getInstance();
            if (config.guildShoutEnabled && mc.player != null)
                guild.onChat(plain, mc.player.getScoreboardName(), config, cmd -> mc.player.connection.sendCommand(cmd));
        });

        // Remember when YOU use a deployable item, so only your own deployables are tracked.
        UseItemCallback.EVENT.register((player, level, hand) -> {
            Minecraft mc = Minecraft.getInstance();
            if (config.deployableAlert && player == mc.player && mc.level != null && active(mc)) {
                var held = player.getItemInHand(hand);
                if (!held.isEmpty()) {
                    List<Integer> ids = new ArrayList<>();
                    for (Entity e : mc.level.entitiesForRendering()) if (e instanceof ArmorStand) ids.add(e.getId());
                    deployables.onUse(held.getHoverName().getString(), ids);
                }
            }
            return InteractionResult.PASS;
        });

        // Read "Your Bazaar Orders" whenever that menu is open.
        ScreenEvents.AFTER_INIT.register((client, screen, w, h) -> {
            if (screen instanceof AbstractContainerScreen<?> cs && config.orderAlerts && active(client)) {
                ScreenEvents.afterTick(screen).register(s -> orders.scan(cs));
            }
        });
    }

    private void refreshData(Minecraft mc) {
        if (!active(mc) || !(config.fusionEnabled || config.forgeEnabled || config.trackerEnabled || config.orderAlerts)) return;
        long now = System.currentTimeMillis();
        if (now >= nextBazaar) {
            // refresh faster while you have open orders to watch
            int every = config.orderAlerts && orders.count() > 0 ? 20 : Math.max(30, config.refreshSeconds);
            nextBazaar = now + every * 1000L;
            bazaar.refresh();
        }
        if (config.trackerEnabled || config.orderAlerts || config.forgeEnabled) {
            if (!pricing.itemsLoaded() && now >= nextItems) {
                nextItems = now + 60_000L;
                pricing.refreshItems();
            }
            if ((config.trackerEnabled || config.forgeEnabled) && now >= nextBins) {
                nextBins = now + 300_000L;
                pricing.refreshBins(config.lowestBinUrl);
            }
        }
    }

    /** The ding for a deployable that is about to run out. */
    public static void ding() {
        Minecraft mc = Minecraft.getInstance();
        if (config.deployableSound && mc.player != null) mc.player.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1.0f, 2.0f);
    }

    /** Big text in the middle of the screen for one second. */
    private static void renderPopup(net.minecraft.client.gui.GuiGraphicsExtractor g) {
        if (!deployables.popupVisible()) return;
        Minecraft mc = Minecraft.getInstance();
        String t = deployables.popupText;
        float scale = 2.0f;
        int w = mc.font.width(t);
        var pose = g.pose();
        pose.pushMatrix();
        pose.translate(g.guiWidth() / 2f, g.guiHeight() / 2f - 40f);
        pose.scale(scale, scale);
        g.text(mc.font, net.minecraft.network.chat.Component.literal(t).getVisualOrderText(), -w / 2, 0, 0xFFFFAA00, true);
        pose.popMatrix();
    }

    /** True when features should run (always, unless "Only on Hypixel" is on). */
    public static boolean active(Minecraft mc) {
        if (!config.onlyOnHypixel) return true;
        var server = mc.getCurrentServer();
        return server != null && server.ip != null && server.ip.toLowerCase().contains("hypixel");
    }
}
