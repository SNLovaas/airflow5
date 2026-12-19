package com.airflow;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Warns right before a deployable YOU placed runs out (power orb, lantern, umberella, black hole, flare).
 * A deployable counts as yours only when you used the item and a new armor stand showed up next to you within
 * a few seconds, so other players' orbs and flares are never tracked.
 */
public final class DeployableWatch {
    /** One armor stand around you: its entity id, its (colour-free) name and how far away it is (squared). */
    public record Stand(int id, String name, double distSq) { }

    public static final class Tracked {
        public final String label;
        public final boolean flare;
        public int standId;
        public long expiry;
        public boolean warned;
        public boolean fixedLife;   // lifetime is known, so the countdown text is only used when it agrees with the timer
        Tracked(String label, boolean flare, int standId, long expiry) { this.label = label; this.flare = flare; this.standId = standId; this.expiry = expiry; }
        public long secondsLeft(long now) { return Math.max(0, (expiry - now + 999) / 1000); }
    }

        private static final String[] KEYS = {"radiant", "flux", "lantern", "umberella", "black hole", "orb", "wisp"};
    private static final long FLARE_MS = 180_000L;
    private static final long PENDING_MS = 4_000L;
    private static final double NEAR_SQ = 12.0 * 12.0;

    private final List<Tracked> tracked = new ArrayList<>();
    private long useAt = -1;
    private String useLabel = "";
    private boolean useFlare = false;
    private long useLife = -1;      // known lifetime in seconds of the used item, or -1
    private final Set<Integer> baseline = new HashSet<>();

    public volatile String popupText = "";
    public volatile long popupUntil = 0;
    public long fakeNow = -1;   // tests only

    private long now() { return fakeNow >= 0 ? fakeNow : System.currentTimeMillis(); }

    public List<Tracked> tracked() { return tracked; }
    public boolean pending() { return useAt >= 0 && now() - useAt <= PENDING_MS; }
    /** True when entities have to be scanned this tick. */
    public boolean wantsScan() { return pending() || !tracked.isEmpty(); }
    public boolean popupVisible() { return popupUntil > now(); }

    /** The deployable kind of an item name, or null if the item is not a deployable. */
    static String kind(String itemName) {
        String n = itemName.replaceAll("§.", "").toLowerCase(Locale.ROOT);
        if (n.contains("flare")) return "flare";
        if (n.contains("power orb") || n.contains("lantern") || n.contains("umberella") || n.contains("black hole") || n.contains("wisp")) return "stand";
        return null;
    }

    /** Called when you right-click with an item. standIdsNow = armor stands that already exist. */
    public void onUse(String itemName, Iterable<Integer> standIdsNow) {
        String k = kind(itemName);
        if (k == null) return;
        useAt = now();
        useLabel = itemName.replaceAll("§.", "").trim();
        useFlare = k.equals("flare");
        String low = itemName.toLowerCase(Locale.ROOT);
        useLife = useFlare ? 180 : low.contains("wisp") ? 300 : -1;
        baseline.clear();
        for (int id : standIdsNow) baseline.add(id);
    }

    /** Run every tick. stands may be empty when wantsScan() was false. warn = called once per deployable (ding). */
    public void tick(List<Stand> stands, Config cfg, Runnable warn) {
        long now = now();
        if (useAt >= 0 && now - useAt > PENDING_MS) useAt = -1;

        // 1) Did my click create a new deployable next to me?
        if (useAt >= 0) {
            for (Stand s : stands) {
                if (baseline.contains(s.id()) || s.distSq() > NEAR_SQ || has(s.id())) continue;
                Long secs = countdown(s.name(), true);
                if (useFlare) {
                    tracked.add(new Tracked(useLabel, true, s.id(), useAt + FLARE_MS));
                    useAt = -1;
                    break;
                }
                if (useLife > 0) {
                    // Known lifetime (Will-o'-wisp = 5 min): ignore stands whose time does not fit, e.g. other short timers.
                    boolean fits = secs != null && Math.abs(secs - useLife) <= 15;
                    if (!fits) continue;
                    Tracked t = new Tracked(useLabel, false, s.id(), useAt + useLife * 1000L);
                    t.fixedLife = true;
                    tracked.add(t);
                    useAt = -1;
                    break;
                }
                if (secs != null) {
                    tracked.add(new Tracked(useLabel, false, s.id(), now + secs * 1000L));
                    useAt = -1;
                    break;
                }
            }
        }
        // Known lifetime but the stand text was never recognised: still count the 5 minutes from the click,
        // as long as some new stand appeared next to you.
        if (useAt >= 0 && useLife > 0 && !useFlare && now - useAt >= 2_500L) {
            boolean any = false;
            for (Stand s : stands) if (!baseline.contains(s.id()) && s.distSq() <= NEAR_SQ) any = true;
            if (any) {
                Tracked t = new Tracked(useLabel, true, -1, useAt + useLife * 1000L);
                tracked.add(t);
                useAt = -1;
            }
        }

        // 2) Keep the countdown in step with the name above the deployable, then warn.
        for (int i = tracked.size() - 1; i >= 0; i--) {
            Tracked t = tracked.get(i);
            if (!t.flare) {
                for (Stand s : stands) {
                    if (s.id() != t.standId) continue;
                    Long secs = countdown(s.name(), true);
                    if (secs != null && (!t.fixedLife || Math.abs(now + secs * 1000L - t.expiry) <= 20_000L)) t.expiry = now + secs * 1000L;
                    break;
                }
            }
            long left = t.expiry - now;
            if (!t.warned && left <= cfg.deployableLeadSeconds * 1000L && left > -5000L) {
                t.warned = true;
                popupText = t.label + " is about to run out!";
                popupUntil = now + 1000L;
                if (warn != null) warn.run();
            }
            if (left < -5000L) tracked.remove(i);
        }
    }

    private boolean has(int id) {
        for (Tracked t : tracked) if (t.standId == id) return true;
        return false;
    }

    private static final Pattern TIME = Pattern.compile("^(.*?)\\s*((?:\\d+\\s*[hms]\\s*)+)$");
    private static final Pattern TOKEN = Pattern.compile("(\\d+)\\s*([hms])");

    /**
     * Time left shown in an armor stand name like "Overflux 54s", "54s" or "Will-o'-wisp 1m 20s", in seconds, else null.
     * A name with other text in front only counts when it names a known deployable, unless relaxed is true
     * (used for a stand that appeared right next to you after you used the item).
     */
    static Long countdown(String name, boolean relaxed) {
        if (name == null) return null;
        String n = name.replaceAll("§.", "").trim();
        Matcher m = TIME.matcher(n);
        if (!m.matches()) return null;
        String prefix = m.group(1).toLowerCase(Locale.ROOT).trim();
        if (!relaxed && !prefix.isEmpty()) {
            boolean known = false;
            for (String k : KEYS) if (prefix.contains(k)) known = true;
            if (!known) return null;
        }
        long total = 0;
        Matcher t = TOKEN.matcher(m.group(2));
        while (t.find()) {
            long v = Long.parseLong(t.group(1));
            total += switch (t.group(2)) { case "h" -> v * 3600; case "m" -> v * 60; default -> v; };
        }
        return total;
    }

    /** Test-sound / test-popup button. */
    public void testPopup(Runnable warn) {
        popupText = "Test Power Orb is about to run out!";
        popupUntil = now() + 1000L;
        if (warn != null) warn.run();
    }
}
