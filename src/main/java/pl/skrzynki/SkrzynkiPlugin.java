package pl.skrzynki;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.File;
import java.util.*;

public final class SkrzynkiPlugin extends JavaPlugin implements Listener, TabExecutor {
    static final float S = 1.25f;   // rozmiar skrzynki w blokach
    static final float LS = 1.2f;   // rozmiar Lucky Blocka
    static final LegacyComponentSerializer LEG = LegacyComponentSerializer.legacyAmpersand();
    static final String PRE = "&6&lSkrzynki &8» &7";
    static final int[] NO_ANIM = {36, 37, 38}, ANIM = {42, 43, 44};
    static final int INFO_SLOT = 40;

    // ---------- ustawienia z config.yml ----------
    int cycle = 300, openAt = 120, closeAt = 260, jumpMin = 200, jumpMax = 400;
    double pushDist = 0.5, pushPower = 0.35;
    int clickCooldown = 10, rouletteSteps = 36, rouletteMin = 1, rouletteMax = 9;
    boolean keysRequired = true;
    String infoCommand = "/portfel", packUrl = "", packSha = "";

    // ---------- typy / dane ----------
    record Type(String key, String name, Material item, int color, String particle, int glow, boolean lucky, float itemScale) {}

    static final class Reward {
        ItemStack item;
        double weight = 10;
        List<String> cmds = new ArrayList<>();
        boolean give = true;
        Reward(ItemStack i) { item = i; }
    }

    static final class Crate {
        final String name;
        String skin;
        final Reward[] rewards = new Reward[27];
        Crate(String n, String s) { name = n; skin = s; }
        double total() { double t = 0; for (Reward r : rewards) if (r != null) t += Math.max(0, r.weight); return t; }
        int count() { int n = 0; for (Reward r : rewards) if (r != null) n++; return n; }
    }

    enum Kind { PREVIEW, ROULETTE, RESULT, EDITOR }

    static final class CrateHolder implements InventoryHolder {
        final Kind kind;
        final Crate crate;
        Inventory inv;
        SkrzynkiPlugin.Roulette roulette;
        CrateHolder(Kind k, Crate c) { kind = k; crate = c; }
        @Override public Inventory getInventory() { return inv; }
    }

    final Map<String, Type> types = new LinkedHashMap<>();
    final Map<String, Crate> crates = new LinkedHashMap<>();
    final Map<UUID, Map<String, Integer>> keyMap = new HashMap<>();
    final Map<UUID, Roulette> active = new HashMap<>();
    final List<Chest> chests = new ArrayList<>();
    final Map<UUID, Long> pushCd = new HashMap<>(), clickCd = new HashMap<>();
    final Random rnd = new Random();
    NamespacedKey idKey;
    File dataFile, cratesFile, keysFile;
    long tick;
    int nextId = 1;

    void reg(String k, String n, Material m, int col, String particle, int glow, float sc) {
        types.put(k, new Type(k, n, m, col, particle, glow, false, sc));
    }

    @Override public void onEnable() {
        saveDefaultConfig();
        readConfig();
        idKey = new NamespacedKey(this, "chest");
        reg("zielona", "Zielona", Material.EMERALD, -1, "happy_villager", 0x3FE06A, .42f);
        reg("fioletowa", "Fioletowa", Material.AMETHYST_SHARD, -1, "witch", 0xA56BFF, .42f);
        reg("czerwona", "Czerwona", Material.FIRE_CHARGE, -1, "flame", 0xFF4A30, .42f);
        reg("zolta", "Zolta", Material.BONE, -1, "end_rod", 0xFFD23A, .45f);
        reg("rozowa", "Rozowa", Material.LEATHER_CHESTPLATE, 0xF06CB8, "heart", 0xFF7AC8, .5f);
        reg("niebieska", "Jasnoniebieska", Material.LEATHER_HELMET, 0x3FC4E8, "snowflake", 0x5FD8FF, .5f);
        types.put("lucky", new Type("lucky", "Lucky Block", Material.PAPER, -1, "", 0xFFC828, true, 1f));
        getDataFolder().mkdirs();
        dataFile = new File(getDataFolder(), "data.yml");
        cratesFile = new File(getDataFolder(), "crates.yml");
        keysFile = new File(getDataFolder(), "keys.yml");
        loadCrates();
        loadKeys();
        load();
        for (String n : List.of("skrzynia", "klucze")) {
            PluginCommand pc = getCommand(n);
            if (pc != null) { pc.setExecutor(this); pc.setTabCompleter(this); }
        }
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 1L, 1L);
    }

    @Override public void onDisable() {
        for (Roulette r : new ArrayList<>(active.values())) r.finish(false);
        save(); saveCrates(); saveKeys();
        for (Chest c : chests) c.remove();
    }

    void readConfig() {
        reloadConfig();
        FileConfiguration f = getConfig();
        cycle = Math.max(60, (int) (f.getDouble("chest-animation.cycle-seconds", 15) * 20));
        openAt = Math.max(14, (int) (f.getDouble("chest-animation.open-at-seconds", 6) * 20));
        closeAt = (int) (f.getDouble("chest-animation.close-at-seconds", 13) * 20);
        if (closeAt > cycle - 12) closeAt = cycle - 12;
        if (closeAt <= openAt + 30) closeAt = openAt + 30;
        if (closeAt > cycle - 12) { cycle = closeAt + 12; }
        jumpMin = Math.max(40, (int) (f.getDouble("lucky-block.jump-min-seconds", 10) * 20));
        jumpMax = Math.max(jumpMin, (int) (f.getDouble("lucky-block.jump-max-seconds", 20) * 20));
        pushDist = f.getDouble("push.distance", 0.5);
        pushPower = f.getDouble("push.power", 0.35);
        clickCooldown = f.getInt("click-cooldown", 10);
        keysRequired = f.getBoolean("keys.required", true);
        infoCommand = f.getString("keys.info-command", "/portfel");
        rouletteSteps = Math.max(10, f.getInt("roulette.steps", 36));
        rouletteMin = Math.max(0, f.getInt("roulette.min-delay-ticks", 1));
        rouletteMax = Math.max(rouletteMin, f.getInt("roulette.max-delay-ticks", 9));
        packUrl = f.getString("resource-pack.url", "");
        packSha = f.getString("resource-pack.sha1", "");
    }

    // ---------- pomocnicze ----------
    static Component comp(String s) { return LEG.deserialize(s).decoration(TextDecoration.ITALIC, false); }

    void msg(CommandSender s, String t) { s.sendMessage(LEG.deserialize(PRE + t)); }

    static ItemStack named(Material m, String name, String... lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta mt = it.getItemMeta();
        mt.displayName(comp(name));
        List<Component> l = new ArrayList<>();
        for (String x : lore) l.add(comp(x));
        mt.lore(l);
        it.setItemMeta(mt);
        return it;
    }

    ItemStack model(String name) {
        ItemStack s = new ItemStack(Material.PAPER);
        ItemMeta m = s.getItemMeta();
        m.setItemModel(new NamespacedKey("skrzynki", name));
        s.setItemMeta(m);
        return s;
    }

    ItemStack floating(Type t) {
        ItemStack s = new ItemStack(t.item());
        if (t.color() >= 0 && s.getItemMeta() instanceof LeatherArmorMeta lm) {
            lm.setColor(Color.fromRGB(t.color()));
            s.setItemMeta(lm);
        }
        return s;
    }

    static Transformation tf(float ty, Quaternionf rot, float sx, float sy, float sz) {
        return new Transformation(new Vector3f(0, ty, 0), rot, new Vector3f(sx, sy, sz), new Quaternionf());
    }

    Particle particle(String name) {
        return Registry.PARTICLE_TYPE.get(NamespacedKey.minecraft(name));
    }

    static byte[] hex(String s) {
        int n = s.length() / 2;
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return b;
    }

    static String norm(String s) {
        return s.toLowerCase(Locale.ROOT).replace('ż', 'z').replace('ź', 'z').replace('ó', 'o').replace('ł', 'l')
                .replace('ą', 'a').replace('ę', 'e').replace('ś', 's').replace('ć', 'c').replace('ń', 'n');
    }

    static Float pf(String s) {
        try { return Float.parseFloat(s); } catch (NumberFormatException ex) { return null; }
    }

    static Integer pi(String s) {
        try { return Integer.parseInt(s); } catch (NumberFormatException ex) { return null; }
    }

    String itemName(ItemStack it) {
        ItemMeta m = it.getItemMeta();
        String n;
        if (m != null && m.hasDisplayName() && m.displayName() != null)
            n = PlainTextComponentSerializer.plainText().serialize(m.displayName());
        else n = it.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ');
        return (it.getAmount() > 1 ? it.getAmount() + "x " : "") + n;
    }

    String skinKey(String s) {
        String k = norm(s);
        if (k.equals("jasnoniebieska")) k = "niebieska";
        return types.containsKey(k) ? k : null;
    }

    // ---------- klasa skrzynki (model 3D) ----------
    final class Chest {
        final int id;
        Type type;
        String crate;
        final Location loc; // srodek podstawy (poziom podlogi)
        float yaw;
        ItemDisplay body, lid, item;
        Interaction hit;
        final int phase;
        float itemAng, wob;
        double lidAng;
        long jumpStart = -1, nextJump;

        Chest(int id, Type t, Location l, float yaw) {
            this.id = id; this.type = t; this.loc = l; this.yaw = yaw;
            this.phase = rnd.nextInt(cycle);
            this.nextJump = tick + 60 + rnd.nextInt(200);
        }

        float size() { return type.lucky() ? LS : S; }
        double half() { return size() / 2.0; }
        boolean valid() { return body != null && body.isValid(); }

        void trySpawn() {
            World w = loc.getWorld();
            int cx = loc.getBlockX() >> 4, cz = loc.getBlockZ() >> 4;
            if (w.isChunkLoaded(cx, cz) && w.getChunkAt(cx, cz).isEntitiesLoaded()) spawn();
        }

        void remove() {
            for (Entity e : new Entity[]{body, lid, item, hit}) if (e != null) e.remove();
            body = lid = item = null; hit = null;
        }

        void setup(ItemDisplay e, ItemStack st, Transformation t) {
            e.setItemStack(st);
            e.setPersistent(false);
            e.setViewRange(1.5f);
            if (!type.lucky()) e.setBrightness(new Display.Brightness(12, 15));
            e.setTransformation(t);
        }

        void spawn() {
            remove();
            World w = loc.getWorld();
            double r = Math.toRadians(yaw);
            final float sz = size();
            Location c = loc.clone().add(0, sz / 2.0, 0);
            c.setYaw(yaw); c.setPitch(0);
            body = w.spawn(c, ItemDisplay.class, e -> setup(e, model(type.lucky() ? "luckyblock" : "chest_body_" + type.key()),
                    tf(0, new Quaternionf(), sz, sz, sz)));
            if (!type.lucky()) {
                Location h = loc.clone().add(Math.sin(r) * half(), S * 10 / 16.0, -Math.cos(r) * half());
                h.setYaw(yaw); h.setPitch(0);
                lid = w.spawn(h, ItemDisplay.class, e -> setup(e, model("chest_lid_" + type.key()),
                        tf(0, new Quaternionf(), S, S, S)));
                Location i = loc.clone().add(0, S + 0.42, 0);
                i.setYaw(yaw);
                item = w.spawn(i, ItemDisplay.class, e -> {
                    setup(e, floating(type), tf(0, new Quaternionf(), type.itemScale(), type.itemScale(), type.itemScale()));
                    e.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.GROUND);
                });
                lidAng = 0; wob = 0;
            }
            hit = w.spawn(loc, Interaction.class, e -> {
                e.setInteractionWidth(sz);
                e.setInteractionHeight(sz);
                e.setResponsive(true);
                e.setPersistent(false);
                e.getPersistentDataContainer().set(idKey, PersistentDataType.INTEGER, id);
            });
        }

        Transformation lidTf(float k) {
            return new Transformation(new Vector3f(), new Quaternionf().rotateZ(wob).rotateX((float) -lidAng),
                    new Vector3f(S * k), new Quaternionf());
        }

        void lidTo(double ang, int dur) {
            lidAng = ang;
            lid.setInterpolationDelay(0);
            lid.setInterpolationDuration(dur);
            lid.setTransformation(lidTf(1f));
        }

        void wobble(float a) {
            wob = a;
            body.setInterpolationDelay(0); body.setInterpolationDuration(2);
            body.setTransformation(tf(0, new Quaternionf().rotateZ(a), S, S, S));
            lid.setInterpolationDelay(0); lid.setInterpolationDuration(2);
            lid.setTransformation(lidTf(1f));
        }

        void pulse() {
            if (!valid() || (type.lucky() && jumpStart >= 0)) return;
            final float sz = size();
            body.setInterpolationDelay(0); body.setInterpolationDuration(2);
            body.setTransformation(tf(0, new Quaternionf(), sz * 1.06f, sz * 1.06f, sz * 1.06f));
            if (lid != null) { lid.setInterpolationDelay(0); lid.setInterpolationDuration(2); lid.setTransformation(lidTf(1.06f)); }
            Bukkit.getScheduler().runTaskLater(SkrzynkiPlugin.this, () -> {
                if (!valid() || (type.lucky() && jumpStart >= 0)) return;
                body.setInterpolationDelay(0); body.setInterpolationDuration(3);
                body.setTransformation(tf(0, new Quaternionf(), sz, sz, sz));
                if (lid != null) { lid.setInterpolationDelay(0); lid.setInterpolationDuration(3); lid.setTransformation(lidTf(1f)); }
            }, 2L);
        }

        void tickChest(long t) {
            long c = (t + phase) % cycle;
            World w = loc.getWorld();
            double x = loc.getX(), y = loc.getY(), z = loc.getZ();
            Particle pt = particle(type.particle());
            Particle.DustOptions dust = new Particle.DustOptions(Color.fromRGB(type.glow()), 0.9f);
            if (t % 4 == 0) {
                double a = t * 0.07;
                for (int i = 0; i < 2; i++) {
                    double q = a + i * Math.PI;
                    w.spawnParticle(Particle.DUST, x + Math.cos(q) * 0.95, y + 0.06, z + Math.sin(q) * 0.95, 1, 0, 0, 0, 0, dust);
                }
            }
            if (c >= openAt - 12 && c < openAt && c % 2 == 0) wobble(((c / 2) % 2 == 0 ? 1 : -1) * 0.035f);
            if (c == openAt) {
                wobble(0);
                lidTo(Math.toRadians(115), 9);
                w.playSound(loc, Sound.BLOCK_CHEST_OPEN, 0.6f, 1.1f);
                w.playSound(loc, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.7f, 1.4f);
                for (int i = 0; i < 14; i++) {
                    double q = i * Math.PI * 2 / 14;
                    w.spawnParticle(Particle.END_ROD, x, y + S, z, 0, Math.cos(q) * 0.12, 0.18, Math.sin(q) * 0.12, 1.0);
                }
                if (pt != null) w.spawnParticle(pt, x, y + S + 0.2, z, 12, 0.3, 0.1, 0.3, 0.04);
            }
            if (c == openAt + 9) lidTo(Math.toRadians(100), 7);
            if (c > openAt + 12 && c < closeAt && t % 2 == 0) {
                double q = t * 0.3, h = y + 0.9 + ((t % 40) / 40.0) * 1.3;
                for (int i = 0; i < 2; i++) {
                    double a2 = q + i * Math.PI;
                    w.spawnParticle(Particle.DUST, x + Math.cos(a2) * 0.6, h, z + Math.sin(a2) * 0.6, 1, 0, 0, 0, 0, dust);
                }
                if (t % 6 == 0) w.spawnParticle(Particle.END_ROD, x, y + S + 0.1, z, 1, 0.2, 0.05, 0.2, 0.01);
                if (pt != null && t % 10 == 0) w.spawnParticle(pt, x, y + S + 0.3, z, 2, 0.25, 0.1, 0.25, 0.01);
            }
            if (c == closeAt) lidTo(0, 8);
            if (c == closeAt + 8) {
                w.playSound(loc, Sound.BLOCK_CHEST_CLOSE, 0.6f, 1.1f);
                pulse();
                w.spawnParticle(Particle.CLOUD, x, y + 0.1, z, 5, 0.5, 0.02, 0.5, 0.01);
            }
            if ((t + id * 3L) % 20 == 0) {
                boolean open = c >= openAt && c < closeAt;
                long k = (t + id * 3L) / 20;
                itemAng += (float) (open ? Math.PI * 0.75 : Math.PI / 2);
                float yy = (float) (0.06 * Math.sin(k * Math.PI / 2)) + (open ? 0.22f : 0f);
                item.setInterpolationDelay(0); item.setInterpolationDuration(20);
                float s = type.itemScale();
                item.setTransformation(tf(yy, new Quaternionf().rotateY(itemAng), s, s, s));
            }
        }

        static double jumpY(long d) {
            if (d < 0 || d > 20) return 0;
            double[] ys = {0, .7, 1.15, .7, 0};
            int i = (int) (d / 5);
            if (i >= 4) return 0;
            double f = (d % 5) / 5.0;
            return ys[i] + (ys[i + 1] - ys[i]) * f;
        }

        void frame(float y, int steps, float sx, float sy, float sz, int dur) {
            body.setInterpolationDelay(0);
            body.setInterpolationDuration(dur);
            body.setTransformation(tf(y, new Quaternionf().rotateY((float) (steps * Math.PI / 2)), sx, sy, sz));
        }

        void tickLucky(long t) {
            World w = loc.getWorld();
            if (jumpStart < 0 && t >= nextJump) {
                jumpStart = t;
                w.playSound(loc, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.7f, 1.3f);
            }
            long d = jumpStart < 0 ? -1 : t - jumpStart;
            if (d == 0) frame(.7f, 1, LS, LS, LS, 5);
            else if (d == 5) frame(1.15f, 2, LS, LS, LS, 5);
            else if (d == 10) frame(.7f, 3, LS, LS, LS, 5);
            else if (d == 15) frame(0f, 4, LS, LS, LS, 5);
            else if (d == 20) {
                frame(-0.1f, 4, LS * 1.15f, 1.0f, LS * 1.15f, 3);
                w.playSound(loc, Sound.BLOCK_WOOD_FALL, 0.8f, 0.9f);
                w.spawnParticle(Particle.CLOUD, loc.getX(), loc.getY() + 0.1, loc.getZ(), 6, 0.5, 0.02, 0.5, 0.01);
            } else if (d == 23) frame(0f, 4, LS, LS, LS, 3);
            else if (d > 26) {
                jumpStart = -1;
                nextJump = t + jumpMin + rnd.nextInt(jumpMax - jumpMin + 1);
                body.setInterpolationDelay(0); body.setInterpolationDuration(0);
                body.setTransformation(tf(0, new Quaternionf(), LS, LS, LS));
            }
            if (t % 2 == 0) ring(t, d);
        }

        void ring(long t, long d) {
            double cy = loc.getY() + 0.6 + jumpY(d);
            double ph = t * 0.12, tilt = Math.toRadians(22), pr = t * 0.012;
            Particle.DustOptions a = new Particle.DustOptions(Color.fromRGB(255, 200, 40), 1.0f);
            Particle.DustOptions b = new Particle.DustOptions(Color.fromRGB(255, 120, 20), 0.8f);
            World w = loc.getWorld();
            for (int i = 0; i < 8; i++) {
                double th = ph + i * Math.PI / 4;
                Vector v = new Vector(1.05 * Math.cos(th), 0, 1.05 * Math.sin(th));
                v.rotateAroundX(tilt);
                v.rotateAroundY(pr);
                w.spawnParticle(Particle.DUST, loc.getX() + v.getX(), cy + v.getY(), loc.getZ() + v.getZ(),
                        1, 0, 0, 0, 0, i % 2 == 0 ? a : b);
            }
        }
    }

    // ---------- petla ----------
    void tick() {
        tick++;
        for (Chest c : chests) {
            if (!c.valid()) { if (tick % 40 == 0) c.trySpawn(); continue; }
            if (c.type.lucky()) c.tickLucky(tick); else c.tickChest(tick);
        }
        if (tick % 2 == 0) knock();
    }

    void knock() {
        for (Chest c : chests) {
            if (!c.valid()) continue;
            double psi = Math.toRadians(c.yaw), cs = Math.cos(psi), sn = Math.sin(psi);
            final double H = c.half();
            final float SZ = c.size();
            for (Player p : c.loc.getWorld().getPlayers()) {
                if (p.getGameMode() == GameMode.SPECTATOR || p.hasPermission("skrzynki.bypass")) continue;
                Location pl = p.getLocation();
                double dx = pl.getX() - c.loc.getX(), dz = pl.getZ() - c.loc.getZ(), dy = pl.getY() - c.loc.getY();
                if (Math.abs(dx) > 3 || Math.abs(dz) > 3 || dy > SZ - 0.05 || dy < -1.8) continue;
                double lx = dx * cs + dz * sn, lz = -dx * sn + dz * cs;
                double ex = lx - Math.max(-H, Math.min(H, lx));
                double ez = lz - Math.max(-H, Math.min(H, lz));
                double dist = Math.hypot(ex, ez);
                if (dist > pushDist) continue;
                if (dist < 1e-6) {
                    if (Math.abs(lx) > Math.abs(lz)) { ex = lx >= 0 ? 1 : -1; ez = 0; }
                    else { ex = 0; ez = lz >= 0 ? 1 : -1; }
                } else { ex /= dist; ez /= dist; }
                Long last = pushCd.get(p.getUniqueId());
                if (last != null && tick - last < 8) continue;
                pushCd.put(p.getUniqueId(), tick);
                double wx = ex * cs - ez * sn, wz = ex * sn + ez * cs;
                p.setVelocity(new Vector(wx * pushPower, 0.14, wz * pushPower));
                p.getWorld().playSound(pl, Sound.ENTITY_SLIME_JUMP, 0.5f, 1.5f);
                c.pulse();
            }
        }
    }

    // ---------- klucze ----------
    int getKeys(UUID u, String crate) {
        Map<String, Integer> m = keyMap.get(u);
        return m == null ? 0 : m.getOrDefault(crate, 0);
    }

    void addKeys(UUID u, String crate, int n) {
        Map<String, Integer> m = keyMap.computeIfAbsent(u, k -> new HashMap<>());
        m.put(crate, Math.max(0, m.getOrDefault(crate, 0) + n));
        saveKeys();
    }

    void saveKeys() {
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<UUID, Map<String, Integer>> e : keyMap.entrySet())
            for (Map.Entry<String, Integer> k : e.getValue().entrySet())
                if (k.getValue() > 0) y.set(e.getKey() + "." + k.getKey(), k.getValue());
        try { y.save(keysFile); } catch (Exception ex) { getLogger().severe("Blad zapisu keys.yml: " + ex.getMessage()); }
    }

    void loadKeys() {
        if (!keysFile.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(keysFile);
        for (String u : y.getKeys(false)) {
            ConfigurationSection s = y.getConfigurationSection(u);
            if (s == null) continue;
            try {
                Map<String, Integer> m = new HashMap<>();
                for (String c : s.getKeys(false)) m.put(c, s.getInt(c));
                keyMap.put(UUID.fromString(u), m);
            } catch (IllegalArgumentException ignored) { }
        }
    }

    // ---------- skrzynki (definicje nagrod) ----------
    void saveCrates() {
        YamlConfiguration y = new YamlConfiguration();
        for (Crate cr : crates.values()) {
            String p = "crates." + cr.name + ".";
            y.set(p + "skin", cr.skin);
            for (int i = 0; i < 27; i++) {
                Reward r = cr.rewards[i];
                if (r == null) continue;
                String rp = p + "rewards." + i + ".";
                y.set(rp + "item", r.item);
                y.set(rp + "weight", r.weight);
                y.set(rp + "commands", r.cmds);
                y.set(rp + "give", r.give);
            }
        }
        try { y.save(cratesFile); } catch (Exception ex) { getLogger().severe("Blad zapisu crates.yml: " + ex.getMessage()); }
    }

    void loadCrates() {
        if (!cratesFile.exists()) {
            String[][] d = {{"zwierzaki", "zielona"}, {"starbox", "fioletowa"}, {"kostiumy", "rozowa"},
                    {"epicbox", "niebieska"}, {"firebox", "czerwona"}, {"luckyblok", "lucky"}};
            for (String[] x : d) crates.put(x[0], new Crate(x[0], x[1]));
            saveCrates();
            return;
        }
        ConfigurationSection sec = YamlConfiguration.loadConfiguration(cratesFile).getConfigurationSection("crates");
        if (sec == null) return;
        for (String name : sec.getKeys(false)) {
            ConfigurationSection c = sec.getConfigurationSection(name);
            if (c == null) continue;
            Crate cr = new Crate(name, c.getString("skin", "zielona"));
            ConfigurationSection rs = c.getConfigurationSection("rewards");
            if (rs != null) for (String k : rs.getKeys(false)) {
                Integer i = pi(k);
                ConfigurationSection r = rs.getConfigurationSection(k);
                if (i == null || i < 0 || i > 26 || r == null) continue;
                ItemStack it = r.getItemStack("item");
                if (it == null) continue;
                Reward rw = new Reward(it);
                rw.weight = r.getDouble("weight", 10);
                rw.cmds = new ArrayList<>(r.getStringList("commands"));
                rw.give = r.getBoolean("give", true);
                cr.rewards[i] = rw;
            }
            crates.put(name, cr);
        }
    }

    // ---------- losowanie / nagrody ----------
    Reward pick(Crate cr) {
        double tot = cr.total();
        if (tot <= 0) return null;
        double r = rnd.nextDouble() * tot;
        for (Reward x : cr.rewards) {
            if (x == null) continue;
            r -= Math.max(0, x.weight);
            if (r < 0) return x;
        }
        for (int i = 26; i >= 0; i--) if (cr.rewards[i] != null) return cr.rewards[i];
        return null;
    }

    Reward anyReward(Crate cr) {
        List<Reward> l = new ArrayList<>();
        for (Reward r : cr.rewards) if (r != null) l.add(r);
        return l.get(rnd.nextInt(l.size()));
    }

    void give(Player p, Reward r) {
        if (r.give) {
            Map<Integer, ItemStack> left = p.getInventory().addItem(r.item.clone());
            for (ItemStack it : left.values()) p.getWorld().dropItemNaturally(p.getLocation(), it);
        }
        for (String cm : r.cmds) Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cm.replace("%player%", p.getName()));
        msg(p, "Wygrałeś: &e" + itemName(r.item));
    }

    void tryOpen(Player p, Crate cr, boolean anim) {
        if (active.containsKey(p.getUniqueId())) return;
        if (cr.count() == 0 || cr.total() <= 0) { msg(p, "&cTa skrzynka nie ma jeszcze nagród."); return; }
        if (keysRequired) {
            if (getKeys(p.getUniqueId(), cr.name) < 1) {
                p.closeInventory();
                msg(p, "&cNie masz klucza do skrzynki &e" + cr.name + "&c! &7Kup go pod komendą &e" + infoCommand);
                p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 1f, 1f);
                return;
            }
            addKeys(p.getUniqueId(), cr.name, -1);
        }
        Reward win = pick(cr);
        if (win == null) return;
        if (anim) {
            Roulette r = new Roulette(p, cr, win);
            active.put(p.getUniqueId(), r);
        } else {
            give(p, win);
            openResult(p, cr, win);
        }
    }

    final class Roulette extends BukkitRunnable {
        final Player p;
        final Crate cr;
        final Reward win;
        final List<ItemStack> strip = new ArrayList<>();
        final Inventory inv;
        final CrateHolder h;
        final int steps;
        int offset = 0, wait = 0, hold = -1;
        boolean done = false;

        Roulette(Player p, Crate cr, Reward win) {
            this.p = p; this.cr = cr; this.win = win;
            this.steps = rouletteSteps;
            h = new CrateHolder(Kind.ROULETTE, cr);
            inv = Bukkit.createInventory(h, 27, comp("Losowanie: " + cr.name));
            h.inv = inv; h.roulette = this;
            for (int i = 0; i < steps + 9; i++) strip.add(anyReward(cr).item.clone());
            strip.set(steps + 4, win.item.clone());
            render();
            p.openInventory(inv);
            runTaskTimer(SkrzynkiPlugin.this, 1L, 1L);
        }

        void render() {
            for (int i = 0; i < 9; i++) inv.setItem(9 + i, strip.get(offset + i));
        }

        @Override public void run() {
            if (done) { cancel(); return; }
            if (!p.isOnline()) { finish(false); return; }
            if (hold >= 0) {
                hold--;
                if (hold <= 0) finish(true);
                return;
            }
            if (wait > 0) { wait--; return; }
            offset++;
            render();
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 0.8f + Math.min(1.2f, offset * 0.03f));
            if (offset >= steps) {
                hold = 30;
                p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1.2f);
                return;
            }
            double t = offset / (double) steps;
            wait = (int) Math.round(rouletteMin + (rouletteMax - rouletteMin) * t * t * t);
        }

        void finish(boolean show) {
            if (done) return;
            done = true;
            try { cancel(); } catch (IllegalStateException ignored) { }
            active.remove(p.getUniqueId());
            give(p, win);
            if (show && p.isOnline()) openResult(p, cr, win);
        }
    }

    // ---------- GUI ----------
    void openPreview(Player p, Crate cr) {
        CrateHolder h = new CrateHolder(Kind.PREVIEW, cr);
        Inventory inv = Bukkit.createInventory(h, 45, comp("Skrzynka: " + cr.name));
        h.inv = inv;
        double tot = cr.total();
        for (int i = 0; i < 27; i++) {
            Reward r = cr.rewards[i];
            if (r == null) continue;
            ItemStack it = r.item.clone();
            ItemMeta m = it.getItemMeta();
            List<Component> lore = m.lore() != null ? new ArrayList<>(m.lore()) : new ArrayList<>();
            lore.add(comp(""));
            lore.add(comp("&7Szansa: &e" + String.format(Locale.US, "%.2f", tot <= 0 ? 0 : Math.max(0, r.weight) / tot * 100) + "%"));
            m.lore(lore);
            it.setItemMeta(m);
            inv.setItem(i, it);
        }
        ItemStack orange = named(Material.ORANGE_DYE, "&e&lOTWÓRZ BEZ ANIMACJI",
                "&8» &7Otwiera skrzynkę natychmiastowo", "&8» &7z pominięciem &fanimacji losowania&7.", "",
                "&8» &e&lKliknij LPM&e, aby otworzyć!");
        ItemStack lime = named(Material.LIME_DYE, "&a&lOTWÓRZ Z ANIMACJĄ",
                "&8» &7Uruchamia &epełną animację losowania&7!", "&8» &7Poczuj emocje z dropu &fnagrody&7.", "",
                "&8» &a&lKliknij LPM&a, aby wylosować!");
        ItemStack sign = named(Material.OAK_SIGN, "&e&lINFORMACJA",
                "&8» &7Klucze do skrzynek możesz", "&8» &7zakupić pod komendą: &e" + infoCommand);
        for (int s : NO_ANIM) inv.setItem(s, orange.clone());
        for (int s : ANIM) inv.setItem(s, lime.clone());
        inv.setItem(INFO_SLOT, sign);
        p.openInventory(inv);
    }

    void openResult(Player p, Crate cr, Reward win) {
        CrateHolder h = new CrateHolder(Kind.RESULT, cr);
        Inventory inv = Bukkit.createInventory(h, 27, comp("Wygrana: " + cr.name));
        h.inv = inv;
        inv.setItem(11, anyReward(cr).item.clone());
        inv.setItem(13, win.item.clone());
        inv.setItem(15, anyReward(cr).item.clone());
        p.openInventory(inv);
        p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.2f);
        p.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, p.getLocation().add(0, 1.2, 0), 25, 0.5, 0.5, 0.5, 0.3);
    }

    void openEditor(Player p, Crate cr) {
        CrateHolder h = new CrateHolder(Kind.EDITOR, cr);
        Inventory inv = Bukkit.createInventory(h, 27, comp("Edytor: " + cr.name));
        h.inv = inv;
        for (int i = 0; i < 27; i++) if (cr.rewards[i] != null) inv.setItem(i, cr.rewards[i].item.clone());
        p.openInventory(inv);
    }

    void saveEditor(CrateHolder h) {
        for (int i = 0; i < 27; i++) {
            ItemStack it = h.inv.getItem(i);
            if (it == null || it.getType().isAir()) { h.crate.rewards[i] = null; continue; }
            Reward old = h.crate.rewards[i];
            if (old != null && old.item.isSimilar(it)) old.item = it.clone();
            else h.crate.rewards[i] = new Reward(it.clone());
        }
        saveCrates();
    }

    // ---------- zdarzenia ----------
    @EventHandler public void onInvClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof CrateHolder h)) return;
        if (h.kind == Kind.EDITOR) return;
        e.setCancelled(true);
        if (h.kind != Kind.PREVIEW || !(e.getWhoClicked() instanceof Player p)) return;
        if (e.getClickedInventory() != e.getView().getTopInventory() || e.getClick() != ClickType.LEFT) return;
        int s = e.getSlot();
        for (int x : NO_ANIM) if (x == s) { tryOpen(p, h.crate, false); return; }
        for (int x : ANIM) if (x == s) { tryOpen(p, h.crate, true); return; }
        if (s == INFO_SLOT) msg(p, "Klucze do skrzynek kupisz pod komendą &e" + infoCommand);
    }

    @EventHandler public void onInvDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof CrateHolder h && h.kind != Kind.EDITOR) e.setCancelled(true);
    }

    @EventHandler public void onInvClose(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder() instanceof CrateHolder h)) return;
        if (h.kind == Kind.EDITOR) { saveEditor(h); if (e.getPlayer() instanceof Player p) msg(p, "Zapisano nagrody skrzynki &e" + h.crate.name); }
        else if (h.kind == Kind.ROULETTE && h.roulette != null && !h.roulette.done) h.roulette.finish(false);
    }

    @EventHandler public void onQuit(PlayerQuitEvent e) {
        Roulette r = active.get(e.getPlayer().getUniqueId());
        if (r != null) r.finish(false);
    }

    @EventHandler public void onChestClick(PlayerInteractEntityEvent e) {
        if (!(e.getRightClicked() instanceof Interaction in) || e.getHand() != EquipmentSlot.HAND) return;
        Integer id = in.getPersistentDataContainer().get(idKey, PersistentDataType.INTEGER);
        if (id == null) return;
        e.setCancelled(true);
        Chest c = byId(id);
        if (c == null) return;
        Player p = e.getPlayer();
        Long last = clickCd.get(p.getUniqueId());
        if (last != null && tick - last < clickCooldown) return;
        clickCd.put(p.getUniqueId(), tick);
        Crate cr = c.crate == null ? null : crates.get(c.crate);
        if (cr == null) { msg(p, "&cTa skrzynia nie ma przypisanej skrzynki."); return; }
        c.pulse();
        openPreview(p, cr);
    }

    @EventHandler public void onJoin(PlayerJoinEvent e) {
        if (packUrl.isBlank()) return;
        try { e.getPlayer().setResourcePack(packUrl, packSha.isBlank() ? null : hex(packSha)); }
        catch (Exception ex) { getLogger().warning("Nie udalo sie wyslac resource packa: " + ex.getMessage()); }
    }

    Chest byId(int id) { for (Chest c : chests) if (c.id == id) return c; return null; }

    Chest nearest(Location l, double r) {
        Chest best = null; double bd = r * r;
        for (Chest c : chests) {
            if (c.loc.getWorld() != l.getWorld()) continue;
            double d = c.loc.distanceSquared(l);
            if (d <= bd) { bd = d; best = c; }
        }
        return best;
    }

    // ---------- dane postawionych modeli ----------
    void save() {
        YamlConfiguration y = new YamlConfiguration();
        for (Chest c : chests) {
            String p = "chests." + c.id + ".";
            y.set(p + "type", c.type.key());
            y.set(p + "crate", c.crate);
            y.set(p + "world", c.loc.getWorld().getName());
            y.set(p + "x", c.loc.getX()); y.set(p + "y", c.loc.getY()); y.set(p + "z", c.loc.getZ());
            y.set(p + "yaw", c.yaw);
        }
        try { y.save(dataFile); } catch (Exception ex) { getLogger().severe("Blad zapisu data.yml: " + ex.getMessage()); }
    }

    void load() {
        if (!dataFile.exists()) return;
        ConfigurationSection sec = YamlConfiguration.loadConfiguration(dataFile).getConfigurationSection("chests");
        if (sec == null) return;
        for (String k : sec.getKeys(false)) {
            ConfigurationSection c = sec.getConfigurationSection(k);
            if (c == null) continue;
            Type t = types.get(c.getString("type", ""));
            World w = Bukkit.getWorld(c.getString("world", ""));
            if (t == null || w == null) continue;
            Chest ch = new Chest(Integer.parseInt(k), t, new Location(w, c.getDouble("x"), c.getDouble("y"), c.getDouble("z")), (float) c.getDouble("yaw"));
            ch.crate = c.getString("crate");
            chests.add(ch);
            nextId = Math.max(nextId, ch.id + 1);
        }
    }

    Chest placeChest(Player p, Crate cr, Float yaw) {
        Type t = types.get(cr.skin);
        if (t == null) t = types.get("zielona");
        Block b = p.getTargetBlockExact(6);
        Location at = b != null ? b.getLocation().add(0.5, 1, 0.5) : p.getLocation().getBlock().getLocation().add(0.5, 0, 0.5);
        float y = yaw != null ? yaw : p.getLocation().getYaw() + 180f;
        Chest c = new Chest(nextId++, t, at, y);
        c.crate = cr.name;
        chests.add(c);
        c.spawn();
        save();
        return c;
    }

    // ---------- komendy ----------
    void help(CommandSender s) {
        s.sendMessage(LEG.deserialize("&6&lSKRZYNKI &8- &7komendy administracyjne (&e/skrzynia&7)"));
        String[] l = {
            "&e/skrzynia stworz <nazwa> [kolor] [kąt] &8- &7tworzy skrzynkę; z kolorem od razu stawia ją tam, gdzie patrzysz",
            "&e/skrzynia usun <nazwa> &8- &7usuwa skrzynkę razem ze wszystkimi jej modelami",
            "&e/skrzynia lista &8- &7lista skrzynek",
            "&e/skrzynia info <nazwa> &8- &7nagrody, szanse i komendy skrzynki",
            "&e/skrzynia edytuj <nazwa> &8- &7GUI: wkładasz itemy-nagrody (zapis przy zamknięciu)",
            "&e/skrzynia podglad <nazwa> &8- &7otwiera GUI skrzynki bez stawiania modelu",
            "&e/skrzynia szansa <nazwa> <slot 1-27> <waga> &8- &7waga nagrody (szansa = waga / suma wag)",
            "&e/skrzynia nagroda <nazwa> <slot> komenda <komenda> &8- &7dodaje komendę do nagrody (&e%player%&7 = nick)",
            "&e/skrzynia nagroda <nazwa> <slot> czysc &8- &7usuwa komendy nagrody",
            "&e/skrzynia nagroda <nazwa> <slot> item <true|false> &8- &7czy dawać item (false = tylko komendy)",
            "&e/skrzynia skin <nazwa> <kolor> &8- &7zmienia wygląd modelu skrzynki",
            "&e/skrzynia postaw <nazwa> [kąt] &8- &7stawia model skrzynki tam, gdzie patrzysz",
            "&e/skrzynia obroc <kąt> &8- &7obraca najbliższy model (6 bloków)",
            "&e/skrzynia zdejmij &8- &7usuwa najbliższy model (nie kasuje skrzynki)",
            "&e/skrzynia czysc potwierdz &8- &7usuwa wszystkie postawione modele",
            "&e/skrzynia klucz dac <gracz> <skrzynka> [ilość] &8- &7daje klucze",
            "&e/skrzynia klucz zabierz <gracz> <skrzynka> [ilość] &8- &7zabiera klucze",
            "&e/skrzynia klucz sprawdz <gracz> &8- &7pokazuje klucze gracza",
            "&e/skrzynia reload &8- &7przeładowuje config.yml",
            "&7Kolory: &fzielona fioletowa czerwona zolta rozowa niebieska lucky",
            "&7Gracz: &e/klucze &7pokazuje jego klucze. Skrzynkę otwiera się PPM na modelu."
        };
        for (String x : l) s.sendMessage(LEG.deserialize(x));
    }

    @Override public boolean onCommand(CommandSender s, Command cmd, String lbl, String[] a) {
        if (cmd.getName().equalsIgnoreCase("klucze")) {
            if (!(s instanceof Player p)) { msg(s, "Tylko dla graczy."); return true; }
            msg(p, "Twoje klucze:");
            boolean any = false;
            for (Crate cr : crates.values()) {
                int n = getKeys(p.getUniqueId(), cr.name);
                if (n > 0) { any = true; p.sendMessage(LEG.deserialize("&8» &e" + cr.name + "&7: &f" + n)); }
            }
            if (!any) p.sendMessage(LEG.deserialize("&8» &7Nie masz żadnych kluczy. Kup je pod &e" + infoCommand));
            return true;
        }
        if (!s.hasPermission("skrzynki.admin")) { msg(s, "&cBrak uprawnień."); return true; }
        if (a.length == 0 || norm(a[0]).equals("pomoc")) { help(s); return true; }
        String sub = norm(a[0]);
        switch (sub) {
            case "stworz" -> {
                if (a.length < 2) { msg(s, "&cUżyj: /skrzynia stworz <nazwa> [kolor] [kąt]"); return true; }
                String name = norm(a[1]);
                if (!name.matches("[a-z0-9_]{1,24}")) { msg(s, "&cNazwa: litery bez polskich znaków, cyfry lub _ (max 24 znaki)."); return true; }
                if (crates.containsKey(name)) { msg(s, "&cSkrzynka o tej nazwie już istnieje."); return true; }
                String skin = "zielona";
                if (a.length > 2) {
                    skin = skinKey(a[2]);
                    if (skin == null) { msg(s, "&cNieznany kolor. Dostępne: " + String.join(", ", types.keySet())); return true; }
                }
                Crate cr = new Crate(name, skin);
                crates.put(name, cr);
                saveCrates();
                msg(s, "Stworzono skrzynkę &e" + name + "&7 (kolor: &f" + skin + "&7). Dodaj nagrody: &e/skrzynia edytuj " + name);
                if (a.length > 2 && s instanceof Player p) {
                    Float yw = a.length > 3 ? pf(a[3]) : null;
                    Chest c = placeChest(p, cr, yw);
                    msg(p, "Postawiono model &e#" + c.id + "&7 pod kątem &f" + Math.round(c.yaw) + "°");
                }
            }
            case "usun" -> {
                Crate cr = a.length > 1 ? crates.get(norm(a[1])) : null;
                if (cr == null) { msg(s, "&cUżyj: /skrzynia usun <nazwa> (sprawdź /skrzynia lista)"); return true; }
                for (Chest c : new ArrayList<>(chests)) if (cr.name.equals(c.crate)) { c.remove(); chests.remove(c); }
                crates.remove(cr.name);
                saveCrates(); save();
                msg(s, "Usunięto skrzynkę &e" + cr.name);
            }
            case "lista" -> {
                if (crates.isEmpty()) { msg(s, "Brak skrzynek."); return true; }
                for (Crate cr : crates.values()) {
                    int placed = 0;
                    for (Chest c : chests) if (cr.name.equals(c.crate)) placed++;
                    s.sendMessage(LEG.deserialize("&8» &e" + cr.name + " &7kolor: &f" + cr.skin + " &7nagród: &f" + cr.count() + " &7modeli: &f" + placed));
                }
            }
            case "info" -> {
                Crate cr = a.length > 1 ? crates.get(norm(a[1])) : null;
                if (cr == null) { msg(s, "&cUżyj: /skrzynia info <nazwa>"); return true; }
                msg(s, "Skrzynka &e" + cr.name + "&7 (kolor: &f" + cr.skin + "&7)");
                double tot = cr.total();
                for (int i = 0; i < 27; i++) {
                    Reward r = cr.rewards[i];
                    if (r == null) continue;
                    s.sendMessage(LEG.deserialize("&8» &7slot &f" + (i + 1) + "&7: &e" + itemName(r.item) + " &7waga &f" + r.weight
                            + " &7(" + String.format(Locale.US, "%.2f", tot <= 0 ? 0 : r.weight / tot * 100) + "%) &7komend: &f" + r.cmds.size()
                            + (r.give ? "" : " &c[bez itemu]")));
                }
            }
            case "edytuj" -> {
                if (!(s instanceof Player p)) { msg(s, "Tylko w grze."); return true; }
                Crate cr = a.length > 1 ? crates.get(norm(a[1])) : null;
                if (cr == null) { msg(s, "&cUżyj: /skrzynia edytuj <nazwa>"); return true; }
                openEditor(p, cr);
            }
            case "podglad" -> {
                if (!(s instanceof Player p)) { msg(s, "Tylko w grze."); return true; }
                Crate cr = a.length > 1 ? crates.get(norm(a[1])) : null;
                if (cr == null) { msg(s, "&cUżyj: /skrzynia podglad <nazwa>"); return true; }
                openPreview(p, cr);
            }
            case "szansa" -> {
                Crate cr = a.length > 3 ? crates.get(norm(a[1])) : null;
                Integer slot = a.length > 3 ? pi(a[2]) : null;
                Float w = a.length > 3 ? pf(a[3]) : null;
                if (cr == null || slot == null || w == null || slot < 1 || slot > 27 || w < 0) { msg(s, "&cUżyj: /skrzynia szansa <nazwa> <slot 1-27> <waga>"); return true; }
                Reward r = cr.rewards[slot - 1];
                if (r == null) { msg(s, "&cW tym slocie nie ma nagrody."); return true; }
                r.weight = w;
                saveCrates();
                msg(s, "Ustawiono wagę &e" + w + "&7. Szansa: &e" + String.format(Locale.US, "%.2f", r.weight / cr.total() * 100) + "%");
            }
            case "nagroda" -> {
                Crate cr = a.length > 3 ? crates.get(norm(a[1])) : null;
                Integer slot = a.length > 3 ? pi(a[2]) : null;
                if (cr == null || slot == null || slot < 1 || slot > 27) { msg(s, "&cUżyj: /skrzynia nagroda <nazwa> <slot> <komenda|czysc|item> ..."); return true; }
                Reward r = cr.rewards[slot - 1];
                if (r == null) { msg(s, "&cW tym slocie nie ma nagrody."); return true; }
                String o = norm(a[3]);
                if (o.equals("komenda") && a.length > 4) {
                    String line = String.join(" ", Arrays.copyOfRange(a, 4, a.length));
                    if (line.startsWith("/")) line = line.substring(1);
                    r.cmds.add(line);
                    msg(s, "Dodano komendę: &f" + line);
                } else if (o.equals("czysc")) { r.cmds.clear(); msg(s, "Wyczyszczono komendy nagrody."); }
                else if (o.equals("item") && a.length > 4) { r.give = Boolean.parseBoolean(a[4]); msg(s, "Dawanie itemu: &f" + r.give); }
                else { msg(s, "&cUżyj: /skrzynia nagroda <nazwa> <slot> komenda <komenda> | czysc | item <true|false>"); return true; }
                saveCrates();
            }
            case "skin" -> {
                Crate cr = a.length > 2 ? crates.get(norm(a[1])) : null;
                String sk = a.length > 2 ? skinKey(a[2]) : null;
                if (cr == null || sk == null) { msg(s, "&cUżyj: /skrzynia skin <nazwa> <kolor> (" + String.join(", ", types.keySet()) + ")"); return true; }
                cr.skin = sk;
                for (Chest c : chests) if (cr.name.equals(c.crate)) { c.type = types.get(sk); if (c.valid()) c.spawn(); }
                saveCrates(); save();
                msg(s, "Zmieniono wygląd skrzynki &e" + cr.name + "&7 na &f" + sk);
            }
            case "postaw" -> {
                if (!(s instanceof Player p)) { msg(s, "Tylko w grze."); return true; }
                Crate cr = a.length > 1 ? crates.get(norm(a[1])) : null;
                if (cr == null) { msg(s, "&cUżyj: /skrzynia postaw <nazwa> [kąt]"); return true; }
                Float yw = a.length > 2 ? pf(a[2]) : null;
                Chest c = placeChest(p, cr, yw);
                msg(p, "Postawiono model &e#" + c.id + "&7 pod kątem &f" + Math.round(c.yaw) + "°");
            }
            case "obroc" -> {
                if (!(s instanceof Player p)) { msg(s, "Tylko w grze."); return true; }
                Chest c = nearest(p.getLocation(), 6);
                Float yw = a.length > 1 ? pf(a[1]) : null;
                if (c == null || yw == null) { msg(p, "&cStań przy modelu i użyj: /skrzynia obroc <kąt>"); return true; }
                c.yaw = yw; c.spawn(); save();
                msg(p, "Obrócono model &e#" + c.id + "&7 na &f" + yw + "°");
            }
            case "zdejmij" -> {
                if (!(s instanceof Player p)) { msg(s, "Tylko w grze."); return true; }
                Chest c = nearest(p.getLocation(), 6);
                if (c == null) { msg(p, "&cNie ma modelu w pobliżu (6 bloków)."); return true; }
                c.remove(); chests.remove(c); save();
                msg(p, "Usunięto model &e#" + c.id);
            }
            case "czysc" -> {
                if (a.length < 2 || !norm(a[1]).equals("potwierdz")) { msg(s, "&cTo usunie wszystkie modele. Wpisz: &e/skrzynia czysc potwierdz"); return true; }
                for (Chest c : chests) c.remove();
                chests.clear(); save();
                msg(s, "Usunięto wszystkie postawione modele.");
            }
            case "klucz" -> {
                if (a.length < 3) { msg(s, "&cUżyj: /skrzynia klucz <dac|zabierz|sprawdz> <gracz> [skrzynka] [ilość]"); return true; }
                String act = norm(a[1]);
                @SuppressWarnings("deprecation") OfflinePlayer op = Bukkit.getOfflinePlayer(a[2]);
                if (!op.isOnline() && !op.hasPlayedBefore()) { msg(s, "&cNie znaleziono gracza &e" + a[2]); return true; }
                UUID u = op.getUniqueId();
                if (act.equals("sprawdz")) {
                    msg(s, "Klucze gracza &e" + a[2] + "&7:");
                    for (Crate cr : crates.values()) {
                        int n = getKeys(u, cr.name);
                        if (n > 0) s.sendMessage(LEG.deserialize("&8» &e" + cr.name + "&7: &f" + n));
                    }
                    return true;
                }
                Crate cr = a.length > 3 ? crates.get(norm(a[3])) : null;
                Integer n = a.length > 4 ? pi(a[4]) : Integer.valueOf(1);
                if (cr == null || n == null || n < 1 || !(act.equals("dac") || act.equals("zabierz"))) {
                    msg(s, "&cUżyj: /skrzynia klucz <dac|zabierz> <gracz> <skrzynka> [ilość]"); return true;
                }
                addKeys(u, cr.name, act.equals("dac") ? n : -n);
                msg(s, (act.equals("dac") ? "Dano " : "Zabrano ") + "&e" + n + "&7 kluczy (&e" + cr.name + "&7) graczowi &e" + a[2]
                        + "&7. Teraz ma: &f" + getKeys(u, cr.name));
                Player on = Bukkit.getPlayer(u);
                if (on != null && act.equals("dac")) msg(on, "Otrzymałeś &e" + n + "&7 kluczy do skrzynki &e" + cr.name + "&7!");
            }
            case "reload" -> { readConfig(); msg(s, "Przeładowano config.yml."); }
            default -> help(s);
        }
        return true;
    }

    @Override public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        List<String> out = new ArrayList<>();
        if (c.getName().equalsIgnoreCase("klucze") || !s.hasPermission("skrzynki.admin")) return out;
        String sub = a.length > 0 ? norm(a[0]) : "";
        if (a.length == 1) out.addAll(List.of("pomoc", "stworz", "usun", "lista", "info", "edytuj", "podglad", "szansa", "nagroda", "skin", "postaw", "obroc", "zdejmij", "czysc", "klucz", "reload"));
        else if (a.length == 2) {
            if (List.of("usun", "info", "edytuj", "podglad", "szansa", "nagroda", "skin", "postaw").contains(sub)) out.addAll(crates.keySet());
            else if (sub.equals("klucz")) out.addAll(List.of("dac", "zabierz", "sprawdz"));
            else if (sub.equals("czysc")) out.add("potwierdz");
        } else if (a.length == 3) {
            if (sub.equals("stworz") || sub.equals("skin")) out.addAll(types.keySet());
            else if (sub.equals("klucz")) for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
            else if (sub.equals("nagroda") || sub.equals("szansa")) for (int i = 1; i <= 27; i++) out.add(String.valueOf(i));
            else if (sub.equals("postaw")) out.addAll(List.of("0", "45", "90", "135", "180", "225", "270", "315"));
        } else if (a.length == 4) {
            if (sub.equals("nagroda")) out.addAll(List.of("komenda", "czysc", "item"));
            else if (sub.equals("klucz")) out.addAll(crates.keySet());
        }
        String pre = a[a.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(pre));
        return out;
    }
}
