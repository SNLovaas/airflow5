package com.airflow;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "!shout vang" in guild chat (written by you) opens a short window. The first people who answer "me" in guild chat
 * are invited with /p. The window closes after the last invite, when the "mineshaft entrance has collapsed"
 * message shows up, or after two minutes.
 */
public final class GuildShout {
    private static final Pattern GUILD = Pattern.compile("^Guild > (?:\\[[^\\]]+\\]\\s*)?(\\w{1,16})(?:\\s*\\[[^\\]]+\\])?:\\s*(.*)$");
    /** "me", "mee", "meee", "meme", "mememe"... any run of m and e that starts with m and ends with e. */
    private static final Pattern ME = Pattern.compile("^(?:m+e+)+$");
    private static final long WINDOW_MS = 120_000L;

    private long openUntil = 0;
    private final List<String> invited = new ArrayList<>();
    public volatile String status = "Waiting for you to write the trigger in guild chat.";
    public long fakeNow = -1;   // tests only

    private long now() { return fakeNow >= 0 ? fakeNow : System.currentTimeMillis(); }

    public boolean isOpen() { return openUntil > now(); }
    public List<String> invited() { return invited; }

    /** Plain chat line (no colour codes). send = runs a command without the slash, e.g. "p Steve". */
    public void onChat(String raw, String myName, Config cfg, Consumer<String> send) {
        if (raw == null) return;
        String msg = raw.replaceAll("§.", "").trim();
        String lower = msg.toLowerCase(Locale.ROOT);

        // The collapse message ends the window, whoever sent it.
        if (isOpen() && lower.contains("mineshaft") && lower.contains("collapsed")) {
            openUntil = 0;
            status = "Mineshaft collapsed. Invited " + invited.size() + ": " + String.join(", ", invited);
            return;
        }
        Matcher m = GUILD.matcher(msg);
        if (!m.matches()) return;
        String who = m.group(1), text = m.group(2).trim();
        boolean mine = myName != null && who.equalsIgnoreCase(myName);

        if (mine && text.equalsIgnoreCase(cfg.guildShoutTrigger.trim())) {
            invited.clear();
            openUntil = now() + WINDOW_MS;
            status = "Open: waiting for \"me\" in guild chat (0/" + cfg.guildShoutInvites + ").";
            return;
        }
        if (!isOpen() || mine) return;
        String word = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z]+$", "");
        if (!ME.matcher(word).matches()) return;
        for (String s : invited) if (s.equalsIgnoreCase(who)) return;
        invited.add(who);
        send.accept("p " + who);
        status = "Invited " + invited.size() + "/" + cfg.guildShoutInvites + ": " + String.join(", ", invited);
        if (invited.size() >= cfg.guildShoutInvites) {
            openUntil = 0;
            status = "Done. Invited " + String.join(", ", invited);
        }
    }
}
