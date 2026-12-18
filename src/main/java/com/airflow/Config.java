package com.airflow;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

/** All user settings. Saved as config/airflow/config.json. */
public final class Config {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    public static final Path DIR = FabricLoader.getInstance().getConfigDir().resolve("airflow");
    private static final Path FILE = DIR.resolve("config.json");

    public int version = 2;                    // settings version, used to migrate older config files

    // Feature toggles
    public boolean trackerEnabled = true;
    public boolean hudVisible = true;
    public boolean fusionEnabled = true;
    public boolean onlyOnHypixel = true;
    public boolean debugChatLog = false;
    public boolean orderAlerts = true;         // chat reminder when a Bazaar order is undercut / overcut
    public int orderAlertRepeatMin = 5;        // repeat the reminder every N minutes while still outbid (0 = once)

    // High Class Archfiend Helmet tracker
    public boolean showTotalMode = false;      // false = this session, true = all time
    public long minItemValue = 5_000_000L;     // items worth less than this (each) are ignored
    public int maxRows = 8;                    // rows shown per section on screen
    public int hudX = 10, hudY = 60;
    public float hudScale = 1.0f;
    // Lowest BIN feed: flat JSON map of item ID -> price (same feed other SkyBlock mods use).
    public String lowestBinUrl = "https://api.eliteskyblock.com/resources/auctions/neu";

    // Fusion flip settings
    public boolean sellInstantly = false;      // true = Insta Sell, false = Sell Offer (how most people sell shards)
    public double bazaarTaxPercent = 1.0;      // 1.25 base, lower with the Bazaar Flipper (Community Shop) upgrades
    public int refreshSeconds = 60;
    public double marketShare = 0.10;          // share of the weekly Bazaar volume you expect to get (0-1)
    public double minFusionsPerHour = 1.0;     // hide flips the market can't support at least this often
    public long budget = 0;                    // coins you want to flip with; 0 = no limit
    public int maxChain = 1;                   // 1 = buy both inputs, 2-4 = inputs may be fused too (longer chains)
    public double instaBuySpreadPercent = 3.0; // shopping list: insta buy a shard when buy order saves less than this %
    public boolean fusionBuyOrders = true;     // fusion list: true = buy orders, false = insta buy

    // Guild shout helper: "!shout vang" in guild chat, then the first people to answer "me" get a party invite
    public boolean guildShoutEnabled = true;
    public String guildShoutTrigger = "!shout vang";
    public int guildShoutInvites = 3;

    // Deployable alert: warns right before a deployable you placed runs out
    public boolean deployableAlert = true;
    public int deployableLeadSeconds = 2;      // warn this many seconds before it ends
    public boolean deployableSound = true;

    // Forge flips
    public boolean forgeEnabled = true;
    public boolean forgeBuyOrders = true;      // true = buy orders for ingredients, false = insta buy
    public boolean forgeSellInstantly = false; // false = Sell Offer, true = Insta Sell
    public int forgeSlots = 5;                 // forge slots you can use (2-7)
    public int quickForgePercent = 0;          // Quick Forge reduction (0-30)
    // Recipe data from SkyShards. A copy is bundled in the jar, this only refreshes it.
    public String fusionDataUrl = "https://skyshards.com/fusion-data.json";

    public static Config load() {
        try {
            if (Files.exists(FILE)) {
                Config c = GSON.fromJson(Files.readString(FILE), Config.class);
                if (c != null) {
                    // Older versions used a different lowest BIN feed; move them to the current one.
                    if (c.lowestBinUrl == null || c.lowestBinUrl.contains("skytools.app")) {
                        c.lowestBinUrl = new Config().lowestBinUrl;
                        c.save();
                    }
                    if (c.fusionDataUrl == null) c.fusionDataUrl = new Config().fusionDataUrl;
                    if (c.guildShoutTrigger == null || c.guildShoutTrigger.isBlank()) c.guildShoutTrigger = new Config().guildShoutTrigger;
                    // v2: fusion outputs are sold as Sell Offers and the tax can be typed in (default 1%).
                    if (c.version < 2) { c.version = 2; c.sellInstantly = false; c.bazaarTaxPercent = 1.0; c.save(); }
                    return c;
                }
            }
        } catch (Exception e) { AirflowClient.LOGGER.warn("Could not read config, using defaults", e); }
        Config c = new Config();
        c.save();
        return c;
    }

    public void save() {
        try {
            Files.createDirectories(DIR);
            Files.writeString(FILE, GSON.toJson(this));
        } catch (Exception e) { AirflowClient.LOGGER.warn("Could not save config", e); }
    }
}
