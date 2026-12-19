package com.guild.bukkit.gui;

import com.guild.bukkit.MessageService;
import org.bukkit.entity.Player;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The single guarded chat-input session store for every SodaGuild inventory
 * panel. Sessions are keyed by viewer UUID, so a player can only ever have one
 * pending input, and the shared player and admin panels cannot consume the same
 * chat message twice.
 *
 * <p>{@link #handleAsyncChat(AsyncPlayerChatEvent)} is the only chat consumer in
 * the plugin and must be invoked from the single {@code AsyncPlayerChatEvent}
 * handler registered on {@link GuildGuiController}. It cancels the event for a
 * viewer with a pending session, then re-validates the session on the primary
 * thread before delivering the text, so a stale, replaced or timed-out session
 * can never submit.</p>
 */
public final class GuildGuiInput {
    /** Why the text is being collected; used for prompts, timeout text and diagnostics. */
    public enum Purpose {
        CREATE_NAME("创建公会"),
        BROWSE_SEARCH("搜索公会"),
        INVITE_PLAYER("邀请玩家"),
        RENAME("公会名称"),
        TAG("公会标签"),
        MOTD("公会公告"),
        TITLE_TEXT("成员称号"),
        NICKNAME("成员昵称"),
        DEPOSIT("存入金额"),
        WITHDRAW("取出金额"),
        CHAT_MESSAGE("公会聊天"),
        OFFICER_CHAT_MESSAGE("管理聊天"),
        ADMIN_SEARCH("管理搜索"),
        ADMIN_SET_EXPERIENCE("设置公会经验"),
        ADMIN_ADJUST_EXPERIENCE("增减公会经验"),
        ADMIN_SET_LEVEL("设置公会等级"),
        ADMIN_RENAME("管理改名"),
        ADMIN_TAG("管理标签"),
        ADMIN_TAG_COLOR("管理标签颜色"),
        ADMIN_MOTD("管理公告"),
        ADMIN_IMPORT_CONFIRM("快照文件名"),
        ADMIN_DELETE_CONFIRM("删除确认公会 ID"),
        ADMIN_REASON("操作原因");

        private final String label;

        Purpose(String label) { this.label = label; }

        public String getLabel() { return label; }
    }

    /** Receives validated input on the Bukkit primary thread. */
    public interface Handler {
        void onText(Player viewer, Session session, String text);
    }

    /** Immutable description of one pending input. */
    public static final class Session {
        private final long token;
        private final UUID viewerId;
        private final Purpose purpose;
        private final long guildId;
        private final UUID targetId;
        private final long expiresAt;
        private final Handler handler;

        private Session(long token, UUID viewerId, Purpose purpose, long guildId, UUID targetId, long expiresAt,
                        Handler handler) {
            this.token = token;
            this.viewerId = viewerId;
            this.purpose = purpose;
            this.guildId = guildId;
            this.targetId = targetId;
            this.expiresAt = expiresAt;
            this.handler = handler;
        }

        public long getToken() { return token; }
        public UUID getViewerId() { return viewerId; }
        public Purpose getPurpose() { return purpose; }
        public long getGuildId() { return guildId; }
        public UUID getTargetId() { return targetId; }
        public long getExpiresAt() { return expiresAt; }
        public boolean isExpiredAt(long now) { return now >= expiresAt; }
    }

    public static final long DEFAULT_TIMEOUT_MILLIS = 60L * 1000L;

    private final JavaPlugin plugin;
    private final MessageService messages;
    private final long timeoutMillis;
    private final AtomicLong tokens = new AtomicLong();
    private final Map<UUID, Session> sessions = new HashMap<UUID, Session>();

    public GuildGuiInput(JavaPlugin plugin, MessageService messages) {
        this(plugin, messages, DEFAULT_TIMEOUT_MILLIS);
    }

    public GuildGuiInput(JavaPlugin plugin, MessageService messages, long timeoutMillis) {
        if (plugin == null) throw new NullPointerException("plugin");
        if (messages == null) throw new NullPointerException("messages");
        if (timeoutMillis <= 0L) throw new IllegalArgumentException("timeoutMillis must be positive");
        this.plugin = plugin;
        this.messages = messages;
        this.timeoutMillis = timeoutMillis;
    }

    /** Replaces any pending session for this viewer and returns the new one. */
    public Session request(Player player, Purpose purpose, long guildId, Handler handler) {
        return request(player, purpose, guildId, null, handler);
    }

    public Session request(Player player, Purpose purpose, long guildId, UUID targetId, Handler handler) {
        if (player == null) throw new NullPointerException("player");
        if (purpose == null) throw new NullPointerException("purpose");
        if (handler == null) throw new NullPointerException("handler");
        Session session = new Session(tokens.incrementAndGet(), player.getUniqueId(), purpose, guildId, targetId,
                System.currentTimeMillis() + timeoutMillis, handler);
        synchronized (sessions) {
            sessions.put(player.getUniqueId(), session);
        }
        messages.send(player, "gui.input-prompt", purpose.getLabel());
        return session;
    }

    /** Returns the live session for this viewer, dropping an expired one. */
    public Session current(UUID viewerId) {
        if (viewerId == null) return null;
        synchronized (sessions) {
            Session session = sessions.get(viewerId);
            if (session != null && session.isExpiredAt(System.currentTimeMillis())) {
                sessions.remove(viewerId);
                return null;
            }
            return session;
        }
    }

    public boolean has(UUID viewerId) {
        return current(viewerId) != null;
    }

    /** Ends the viewer's pending input without any further message. */
    public void clear(UUID viewerId) {
        if (viewerId == null) return;
        synchronized (sessions) {
            sessions.remove(viewerId);
        }
    }

    /** Ends the viewer's pending input and reports the cancellation. */
    public void cancel(UUID viewerId) {
        Session removed;
        synchronized (sessions) {
            removed = sessions.remove(viewerId);
        }
        if (removed == null) return;
        Player player = plugin.getServer().getPlayer(viewerId);
        if (player != null && player.isOnline()) {
            messages.send(player, "gui.input-cancelled");
        }
    }

    /** Drops the session only when it is still the current one; used for idempotent cleanup. */
    public void cancelIfCurrent(UUID viewerId, Session session) {
        if (viewerId == null || session == null) return;
        boolean removed;
        synchronized (sessions) {
            Session stored = sessions.get(viewerId);
            removed = stored != null && stored.getToken() == session.getToken() && sessions.remove(viewerId) != null;
        }
        if (!removed) return;
        Player player = plugin.getServer().getPlayer(viewerId);
        if (player != null && player.isOnline()) {
            messages.send(player, "gui.input-cancelled");
        }
    }

    /** Drops every session of a departing player without messaging. */
    public void clearAll(UUID viewerId) {
        clear(viewerId);
    }

    /** Removes expired sessions; callable from a periodic task on any thread. */
    public int expire() {
        long now = System.currentTimeMillis();
        int removed = 0;
        synchronized (sessions) {
            for (Iterator<Map.Entry<UUID, Session>> iterator = sessions.entrySet().iterator(); iterator.hasNext();) {
                if (iterator.next().getValue().isExpiredAt(now)) {
                    iterator.remove();
                    removed++;
                }
            }
        }
        return removed;
    }

    /**
     * Runs a panel callback on the Bukkit primary thread. Async reward reports may
     * complete on a worker thread, so every re-render goes through here.
     */
    public void runOnPrimaryThread(Runnable task) {
        if (task == null) return;
        if (plugin.getServer().isPrimaryThread()) {
            task.run();
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, task);
    }

    /**
     * The plugin's only chat consumer. Cancels the message when the sender has a
     * pending session and delivers it on the primary thread after re-validation.
     */
    public void handleAsyncChat(AsyncPlayerChatEvent event) {
        final Player player = event.getPlayer();
        final Session pending = current(player.getUniqueId());
        if (pending == null) return;
        event.setCancelled(true);
        final String message = event.getMessage();
        final UUID viewerId = player.getUniqueId();
        plugin.getServer().getScheduler().runTask(plugin, new Runnable() {
            @Override public void run() {
                deliver(viewerId, pending.getToken(), message);
            }
        });
    }

    /**
     * Primary-thread delivery. The token comparison rejects a session that was
     * replaced, cancelled or timed out while the chat event was in flight.
     */
    private void deliver(UUID viewerId, long token, String message) {
        Session session;
        synchronized (sessions) {
            session = sessions.get(viewerId);
            if (session == null || session.getToken() != token || session.isExpiredAt(System.currentTimeMillis())) {
                if (session != null && session.getToken() == token) {
                    sessions.remove(viewerId);
                }
                return;
            }
            sessions.remove(viewerId);
        }
        Player player = plugin.getServer().getPlayer(viewerId);
        if (player == null || !player.isOnline()) return;
        String text = message == null ? "" : message.trim();
        if (isCancel(text)) {
            messages.send(player, "gui.input-cancelled");
            return;
        }
        if (text.isEmpty()) {
            messages.send(player, "gui.input-empty");
            return;
        }
        session.handler.onText(player, session, text);
    }

    private static boolean isCancel(String text) {
        if (text == null || text.isEmpty()) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        return "cancel".equals(lower) || "quit".equals(lower) || "exit".equals(lower)
                || "取消".equals(text) || "退出".equals(text);
    }
}
