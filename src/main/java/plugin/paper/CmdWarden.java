package plugin.paper;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

public final class CmdWarden extends JavaPlugin implements Listener {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private static final Pattern HEX = Pattern.compile("&#([A-Fa-f0-9]{6})");

    private static final String[][] LEGACY = {
            {"&0", "<black>"}, {"&1", "<dark_blue>"}, {"&2", "<dark_green>"}, {"&3", "<dark_aqua>"},
            {"&4", "<dark_red>"}, {"&5", "<dark_purple>"}, {"&6", "<gold>"}, {"&7", "<gray>"},
            {"&8", "<dark_gray>"}, {"&9", "<blue>"}, {"&a", "<green>"}, {"&b", "<aqua>"},
            {"&c", "<red>"}, {"&d", "<light_purple>"}, {"&e", "<yellow>"}, {"&f", "<white>"},
            {"&l", "<bold>"}, {"&o", "<italic>"}, {"&n", "<underlined>"}, {"&m", "<strikethrough>"},
            {"&k", "<obfuscated>"}, {"&r", "<reset>"}
    };

    private static final int PER_PAGE = 45;
    private static final int SLOT_PREVIOUS = 45;
    private static final int SLOT_PAGE = 47;
    private static final int SLOT_SEARCH = 49;
    private static final int SLOT_STATS = 51;
    private static final int SLOT_NEXT = 53;

    private static final DateTimeFormatter FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private record LogEntry(String Name, UUID Uuid, long Time, String Type) {
    }

    private static final class LogMenu implements InventoryHolder {
        private final int Page;
        private final int Pages;
        private final String Filter;
        private final UUID Target;
        private final List<UUID> Keys = new ArrayList<>();
        private Inventory Inv;

        private LogMenu(int Page, int Pages, String Filter, UUID Target) {
            this.Page = Page;
            this.Pages = Pages;
            this.Filter = Filter;
            this.Target = Target;
        }

        @Override
        public Inventory getInventory() {
            return Inv;
        }
    }

    private final Set<String> Blocked = new HashSet<>();
    private final Set<String> Trusted = new HashSet<>();
    private final List<LogEntry> Logs = new ArrayList<>();
    private final Set<UUID> Searching = ConcurrentHashMap.newKeySet();
    private File LogFile;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        Load();
        LogFile = new File(getDataFolder(), "logs.yml");
        LoadLogs();
        getServer().getPluginManager().registerEvents(this, this);

        long Interval = Math.max(1L, getConfig().getLong("check-interval-ticks", 10L));

        new BukkitRunnable() {
            @Override
            public void run() {
                SweepOps();
            }
        }.runTaskTimer(this, 1L, Interval);
    }

    public void Load() {

        Blocked.clear();
        Trusted.clear();
        for (String Cmd : getConfig().getStringList("blocked-commands")) Blocked.add(Cmd.toLowerCase(Locale.ROOT));
        for (String People : getConfig().getStringList("trusted-players")) Trusted.add(People.toLowerCase(Locale.ROOT));
    }

    private void LoadLogs() {
        Logs.clear();
        if (!LogFile.exists()) return;
        YamlConfiguration Cfg = YamlConfiguration.loadConfiguration(LogFile);
        for (Map<?, ?> M : Cfg.getMapList("logs")) {
            try {
                String Name = String.valueOf(M.get("name"));
                UUID Id = UUID.fromString(String.valueOf(M.get("uuid")));
                long Time = ((Number) M.get("time")).longValue();
                Object RawType = M.get("type");
                String Type = RawType == null ? "UNKNOWN" : String.valueOf(RawType);
                Logs.add(new LogEntry(Name, Id, Time, Type));
            } catch (Exception Ignored) {
            }
        }
        Logs.sort((A, B) -> Long.compare(B.Time(), A.Time()));
    }

    private void SaveLogs() {
        YamlConfiguration Cfg = new YamlConfiguration();
        List<Map<String, Object>> Out = new ArrayList<>();
        for (LogEntry L : Logs) {
            Map<String, Object> M = new LinkedHashMap<>();
            M.put("name", L.Name());
            M.put("uuid", L.Uuid().toString());
            M.put("time", L.Time());
            M.put("type", L.Type());
            Out.add(M);
        }
        Cfg.set("logs", Out);
        try {
            Cfg.save(LogFile);
        } catch (IOException E) {
            getLogger().warning("Could not save logs.yml: " + E.getMessage());
        }
    }

    private void Record(String Name, UUID Id, String Type) {
        Logs.add(0, new LogEntry(Name, Id, System.currentTimeMillis(), Type));
        SaveLogs();
    }

    private void RecordConsole(String Raw) {
        String[] Parts = Normalize(Raw).split("\\s+");
        for (int I = 1; I < Parts.length; I++) {
            Player Online = Bukkit.getPlayerExact(Parts[I]);
            if (Online != null) {
                Record(Online.getName(), Online.getUniqueId(), "ATTEMPT");
                return;
            }
            OfflinePlayer Cached = Bukkit.getOfflinePlayerIfCached(Parts[I]);
            if (Cached != null) {
                Record(Cached.getName() != null ? Cached.getName() : Parts[I], Cached.getUniqueId(), "ATTEMPT");
                return;
            }
        }

        // Player never joined: still log the name that was typed after /op
        String Label = Parts[0].toLowerCase(Locale.ROOT);
        int Colon = Label.indexOf(':');
        if (Colon >= 0) Label = Label.substring(Colon + 1);
        if (Label.equals("op") && Parts.length > 1) {
            String Typed = Parts[1];
            UUID Fake = UUID.nameUUIDFromBytes(("OfflinePlayer:" + Typed).getBytes(StandardCharsets.UTF_8));
            Record(Typed, Fake, "ATTEMPT");
            return;
        }

        Record("CONSOLE", new UUID(0L, 0L), "ATTEMPT");
    }

    private static Component Color(String S) {
        S = HEX.matcher(S).replaceAll("<#$1>");
        for (String[] Pair : LEGACY) S = S.replace(Pair[0], Pair[1]);
        return MM.deserialize(S);
    }

    private static String Safe(String S) {
        return MM.escapeTags(S);
    }

    private static ItemStack Item(Material Type, String Name, String... Lore) {
        ItemStack Stack = new ItemStack(Type);
        ItemMeta Meta = Stack.getItemMeta();
        Meta.displayName(Color(Name).decoration(TextDecoration.ITALIC, false));
        if (Lore.length > 0) {
            List<Component> Lines = new ArrayList<>();
            for (String Line : Lore) Lines.add(Color(Line).decoration(TextDecoration.ITALIC, false));
            Meta.lore(Lines);
        }
        Stack.setItemMeta(Meta);
        return Stack;
    }

    private static ItemStack Glow(ItemStack Stack) {
        ItemMeta Meta = Stack.getItemMeta();
        Meta.setEnchantmentGlintOverride(true);
        Stack.setItemMeta(Meta);
        return Stack;
    }

    private String Message(String Key) {
        return getConfig().getString("messages." + Key, "");
    }

    private boolean isTrusted(String Name) {
        return Name != null && Trusted.contains(Name.toLowerCase(Locale.ROOT));
    }

    private String Normalize(String raw) {
        String S = raw.trim();
        if (S.startsWith("/")) S = S.substring(1);
        String lower = S.toLowerCase(Locale.ROOT);
        int run = lower.lastIndexOf(" run ");
        if (run >= 0 && lower.contains("execute")) S = S.substring(run + 5).trim();
        return S;
    }

    private String FirstLabel(String raw) {
        String S = Normalize(raw);
        int sp = S.indexOf(' ');
        return sp < 0 ? S : S.substring(0, sp);
    }

    private String FirstArg(String raw) {
        String[] Parts = Normalize(raw).split("\\s+");
        return Parts.length > 1 ? Parts[1] : null;
    }

    private boolean isBlocked(String label) {
        label = label.toLowerCase(Locale.ROOT);
        int colon = label.indexOf(':');
        if (colon >= 0) label = label.substring(colon + 1);
        if (Blocked.contains(label)) return true;

        Command cmd = Bukkit.getCommandMap().getCommand(label);
        return cmd != null && Blocked.contains(cmd.getName().toLowerCase(Locale.ROOT));
    }

    private void Alert(String text) {
        Component Colored = Color(text);
        getLogger().warning(PlainTextComponentSerializer.plainText().serialize(Colored));
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.sendMessage(Colored);
        }
    }

    private static int Count(List<LogEntry> Entries, String Type) {
        int N = 0;
        for (LogEntry L : Entries) {
            if (L.Type().equals(Type)) N++;
        }
        return N;
    }

    private Map<UUID, List<LogEntry>> Group(String Filter) {
        Map<UUID, List<LogEntry>> Out = new LinkedHashMap<>();
        for (LogEntry L : Logs) {
            Out.computeIfAbsent(L.Uuid(), K -> new ArrayList<>()).add(L);
        }
        if (Filter != null && !Filter.isEmpty()) {
            String Needle = Filter.toLowerCase(Locale.ROOT);
            Out.entrySet().removeIf(En -> !En.getValue().get(0).Name().toLowerCase(Locale.ROOT).contains(Needle));
        }
        return Out;
    }

    private void FillBottom(Inventory Inv, int Page, int Pages, int Shown, int Total, String Unit) {
        ItemStack Filler = Item(Material.GRAY_STAINED_GLASS_PANE, " ");
        for (int Slot = 45; Slot < 54; Slot++) Inv.setItem(Slot, Filler);

        Inv.setItem(SLOT_PREVIOUS, Page > 0
                ? Item(Material.ARROW, "&aPrevious Page", "&7Go to page &f" + Page)
                : Item(Material.RED_STAINED_GLASS_PANE, "&cFirst page"));
        Inv.setItem(SLOT_NEXT, Page < Pages - 1
                ? Item(Material.ARROW, "&aNext Page", "&7Go to page &f" + (Page + 2))
                : Item(Material.RED_STAINED_GLASS_PANE, "&cLast page"));
        Inv.setItem(SLOT_PAGE, Item(Material.PAPER, "&ePage &f" + (Page + 1) + " &7/ &f" + Pages,
                "&7Showing &f" + Shown + " &7of &f" + Total + " &7" + Unit));
    }

    private void OpenPlayers(Player P, int Page, String Filter) {
        Map<UUID, List<LogEntry>> Groups = Group(Filter);
        List<Map.Entry<UUID, List<LogEntry>>> Rows = new ArrayList<>(Groups.entrySet());
        int Pages = Math.max(1, (Rows.size() + PER_PAGE - 1) / PER_PAGE);
        Page = Math.max(0, Math.min(Page, Pages - 1));

        LogMenu Menu = new LogMenu(Page, Pages, Filter, null);
        Inventory Inv = Bukkit.createInventory(Menu, 54,
                Color("<gradient:#DC2626:#F56969>CmdWarden Logs</gradient> &8(" + (Page + 1) + "/" + Pages + ")"));
        Menu.Inv = Inv;

        int Attempts = 0;
        int Ops = 0;
        int Total = 0;
        for (Map.Entry<UUID, List<LogEntry>> Row : Rows) {
            Attempts += Count(Row.getValue(), "ATTEMPT");
            Ops += Count(Row.getValue(), "OP");
            Total += Row.getValue().size();
        }

        int Start = Page * PER_PAGE;
        int End = Math.min(Rows.size(), Start + PER_PAGE);
        for (int I = Start; I < End; I++) {
            Map.Entry<UUID, List<LogEntry>> Row = Rows.get(I);
            List<LogEntry> Items = Row.getValue();
            LogEntry Last = Items.get(0);
            Menu.Keys.add(Row.getKey());
            Inv.setItem(I - Start, Glow(Item(Material.BOOK, "&e" + Safe(Last.Name()),
                    "&7UUID: &f" + Row.getKey(),
                    "&7Attempts: &f" + Count(Items, "ATTEMPT"),
                    "&7Made OP: &f" + Count(Items, "OP"),
                    "&7Total logs: &f" + Items.size(),
                    "&7Last: &f" + FORMAT.format(Instant.ofEpochMilli(Last.Time())),
                    " ",
                    "&aClick to view all logs")));
        }

        if (Rows.isEmpty()) {
            Inv.setItem(22, Item(Material.BARRIER, "&cNo logs found", "&7Nothing has been logged yet."));
        }

        FillBottom(Inv, Page, Pages, End - Start, Rows.size(), "players");

        String FilterLine = Filter == null || Filter.isEmpty()
                ? "&7Filter: &fnone"
                : "&7Filter: &f" + Safe(Filter.replace("&", ""));
        Inv.setItem(SLOT_SEARCH, Glow(Item(Material.COMPASS, "&eSearch by player name",
                "&7Left click: &fsearch",
                "&7Right click: &fclear filter",
                FilterLine)));

        Inv.setItem(SLOT_STATS, Item(Material.WRITABLE_BOOK, "&cStatistics",
                "&7Players: &f" + Rows.size(),
                "&7Attempts: &f" + Attempts,
                "&7Made OP: &f" + Ops,
                "&7Total: &f" + Total));

        P.openInventory(Inv);
    }

    private void OpenPlayerLogs(Player P, int Page, UUID Target, String ParentFilter) {
        List<LogEntry> Entries = new ArrayList<>();
        for (LogEntry L : Logs) {
            if (L.Uuid().equals(Target)) Entries.add(L);
        }
        String Name = Entries.isEmpty() ? "Unknown" : Entries.get(0).Name();
        int Pages = Math.max(1, (Entries.size() + PER_PAGE - 1) / PER_PAGE);
        Page = Math.max(0, Math.min(Page, Pages - 1));

        LogMenu Menu = new LogMenu(Page, Pages, ParentFilter, Target);
        Inventory Inv = Bukkit.createInventory(Menu, 54,
                Color("&8Logs: &c" + Safe(Name) + " &8(" + (Page + 1) + "/" + Pages + ")"));
        Menu.Inv = Inv;

        int Start = Page * PER_PAGE;
        int End = Math.min(Entries.size(), Start + PER_PAGE);
        for (int I = Start; I < End; I++) {
            LogEntry L = Entries.get(I);
            String Date = FORMAT.format(Instant.ofEpochMilli(L.Time()));
            String Label = L.Type().equals("OP") ? "&6Made OP"
                    : L.Type().equals("ATTEMPT") ? "&cAttempt"
                    : "&7Log";
            Inv.setItem(I - Start, Glow(Item(Material.BOOK, Label + " &8- &f" + Date,
                    "&7Player: &f" + Safe(L.Name()),
                    "&7UUID: &f" + L.Uuid(),
                    "&7Type: " + Label,
                    "&7Date: &f" + Date)));
        }

        if (Entries.isEmpty()) {
            Inv.setItem(22, Item(Material.BARRIER, "&cNo logs found", "&7This player has no logs."));
        }

        FillBottom(Inv, Page, Pages, End - Start, Entries.size(), "logs");

        Inv.setItem(SLOT_SEARCH, Item(Material.BARRIER, "&cBack to players", "&7Click to go back"));

        Inv.setItem(SLOT_STATS, Item(Material.REDSTONE, "&cStatistics",
                "&7Attempts: &f" + Count(Entries, "ATTEMPT"),
                "&7Made OP: &f" + Count(Entries, "OP"),
                "&7Total: &f" + Entries.size()));

        P.openInventory(Inv);
    }

    private void Reopen(Player P, LogMenu Menu, int Page) {
        if (Menu.Target == null) {
            OpenPlayers(P, Page, Menu.Filter);
        } else {
            OpenPlayerLogs(P, Page, Menu.Target, Menu.Filter);
        }
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof LogMenu Menu)) return;
        e.setCancelled(true);
        if (e.getClickedInventory() == null || e.getClickedInventory() != e.getInventory()) return;
        if (!(e.getWhoClicked() instanceof Player P)) return;

        int Slot = e.getRawSlot();
        if (Slot == SLOT_PREVIOUS && Menu.Page > 0) {
            Reopen(P, Menu, Menu.Page - 1);
        } else if (Slot == SLOT_NEXT && Menu.Page < Menu.Pages - 1) {
            Reopen(P, Menu, Menu.Page + 1);
        } else if (Menu.Target != null) {
            if (Slot == SLOT_SEARCH) OpenPlayers(P, 0, Menu.Filter);
        } else if (Slot == SLOT_SEARCH) {
            if (e.isRightClick()) {
                OpenPlayers(P, 0, null);
            } else {
                P.closeInventory();
                Searching.add(P.getUniqueId());
                P.sendMessage(Color("&eType a player name in chat to search, or type &fcancel&e."));
            }
        } else if (Slot >= 0 && Slot < PER_PAGE && Slot < Menu.Keys.size()) {
            OpenPlayerLogs(P, 0, Menu.Keys.get(Slot), Menu.Filter);
        }
    }


    @EventHandler
    public void onMenuDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof LogMenu) e.setCancelled(true);
    }

    private int ClearLogs(UUID Target) {
        int Before = Logs.size();
        Logs.removeIf(L -> L.Uuid().equals(Target));
        SaveLogs();
        return Before - Logs.size();
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onSearchChat(AsyncChatEvent e) {
        Player P = e.getPlayer();
        if (!Searching.remove(P.getUniqueId())) return;
        e.setCancelled(true);
        String Text = PlainTextComponentSerializer.plainText().serialize(e.message()).trim();
        Bukkit.getScheduler().runTask(this, () -> {
            if (!P.isOnline()) return;
            if (Text.equalsIgnoreCase("cancel")) {
                OpenPlayers(P, 0, null);
            } else {
                OpenPlayers(P, 0, Text);
            }
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Searching.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPlayerCommand(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (isTrusted(p.getName())) return;
        if (!isBlocked(FirstLabel(e.getMessage()))) return;

        e.setCancelled(true);
        Record(p.getName(), p.getUniqueId(), "ATTEMPT");
        p.sendMessage(Color(Message("blocked-player")));
        Alert(Message("alert-blocked")
                .replace("{sender}", Safe(p.getName()))
                .replace("{command}", Safe(e.getMessage().replaceFirst("^/", ""))));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onConsoleCommand(ServerCommandEvent e) {
        if (!getConfig().getBoolean("block-console", true)) return;
        if (!isBlocked(FirstLabel(e.getCommand()))) return;
        if (isTrusted(FirstArg(e.getCommand()))) return;

        e.setCancelled(true);
        RecordConsole(e.getCommand());
        e.getSender().sendMessage(Color(Message("blocked-console")));
        Alert(Message("alert-blocked")
                .replace("{sender}", Safe(e.getSender().getName()))
                .replace("{command}", Safe(e.getCommand())));
    }

    private void SweepOps() {
        for (OfflinePlayer op : Bukkit.getOperators()) {
            String name = op.getName();
            if (isTrusted(name)) continue;

            op.setOp(false);
            String shown = name != null ? name : op.getUniqueId().toString();
            Record(shown, op.getUniqueId(), "OP");
            Alert(Message("alert-op").replace("{player}", Safe(shown)));

            Player online = op.getPlayer();
            if (online != null) online.sendMessage(Color(Message("op-removed-player")));
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (p.isOp() && !isTrusted(p.getName())) {
            p.setOp(false);
            Record(p.getName(), p.getUniqueId(), "OP");
            Alert(Message("alert-op").replace("{player}", Safe(p.getName())));
            p.sendMessage(Color(Message("op-removed-player")));
        }
    }

    private boolean isAdmin(CommandSender sender) {
        return sender instanceof ConsoleCommandSender
                || sender.hasPermission("cmdwarden.admin")
                || isTrusted(sender.getName());
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        List<String> Out = new ArrayList<>();
        if (args.length != 1) return Out;
        String Typed = args[0].toLowerCase(Locale.ROOT);
        List<String> Options = new ArrayList<>();
        Options.add("logs");
        for (String Option : Options) {
            if (Option.startsWith(Typed)) Out.add(Option);
        }
        return Out;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("logs")) {
            if (sender instanceof Player P) {
                OpenPlayers(P, 0, null);
            } else {
                sender.sendMessage(Color("&cOnly players can open the log menu."));
            }
            return true;
        }
        if (!isAdmin(sender)) {
            sender.sendMessage(Color("&cNo permission."));
            return true;
        }

        return true;
    }

    @Override
    public void onDisable() {
    }
}