package id.hukuman;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.*;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.*;

public class HukumanMati extends JavaPlugin implements Listener {

    private File dataFile;
    private YamlConfiguration data;
    private World penjara;
    /** Player yang sedang dalam animasi (mati atau bebas). */
    private final Set<UUID> animasi = new HashSet<>();
    private final Map<UUID, BossBar> bar = new HashMap<>();
    private boolean teleportPlugin = false;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        dataFile = new File(getDataFolder(), "data.yml");
        data = YamlConfiguration.loadConfiguration(dataFile);
        buatDimensi();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::hitungMundur, 20L, 20L);
    }

    @Override
    public void onDisable() {
        for (UUID id : animasi) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.setGravity(true);
        }
        simpan();
    }

    // ---------- Dimensi ----------

    private static class Kosong extends ChunkGenerator { }

    private void buatDimensi() {
        String nama = getConfig().getString("dimensi.nama", "dimensi_hukuman");
        penjara = new WorldCreator(nama).generator(new Kosong()).createWorld();
        if (penjara == null) throw new IllegalStateException("Gagal membuat dimensi hukuman");
        penjara.setTime(18000);
        int r = getConfig().getInt("dimensi.radius", 7);
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                Material m = (Math.abs(x) == r || Math.abs(z) == r)
                        ? Material.CRYING_OBSIDIAN : Material.POLISHED_BLACKSTONE;
                penjara.getBlockAt(x, 64, z).setType(m);
            }
        }
        penjara.getBlockAt(0, 64, 0).setType(Material.SHROOMLIGHT);
    }

    private Location titikPenjara() {
        return new Location(penjara, 0.5, 65, 0.5);
    }

    // ---------- Data ----------

    private boolean dihukum(Player p) {
        return data.contains(p.getUniqueId().toString());
    }

    private int sisa(Player p) {
        return data.getInt(p.getUniqueId() + ".sisa");
    }

    private void simpan() {
        try {
            data.save(dataFile);
        } catch (IOException e) {
            getLogger().warning("Gagal simpan data.yml: " + e.getMessage());
        }
    }

    private void catatHukuman(Player p, int detik) {
        String k = p.getUniqueId().toString();
        if (!data.contains(k)) data.set(k + ".gamemode", p.getGameMode().name());
        data.set(k + ".sisa", detik);
        data.set(k + ".total", detik);
        simpan();
    }

    static int bacaWaktu(String s) {
        try {
            s = s.trim().toLowerCase(Locale.ROOT);
            int kali = 1;
            char akhir = s.charAt(s.length() - 1);
            if (!Character.isDigit(akhir)) {
                kali = switch (akhir) {
                    case 's' -> 1;
                    case 'm' -> 60;
                    case 'h' -> 3600;
                    case 'd' -> 86400;
                    default -> -1;
                };
                s = s.substring(0, s.length() - 1);
            }
            long hasil = Long.parseLong(s) * kali;
            return (hasil > 0 && hasil <= Integer.MAX_VALUE) ? (int) hasil : -1;
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private int lamaDefault() {
        int d = bacaWaktu(getConfig().getString("lama-hukuman", "5m"));
        return d > 0 ? d : 300;
    }

    // ---------- Mati ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void mati(PlayerDeathEvent e) {
        Player p = e.getEntity();
        if (p.hasPermission("hukumanmati.bypass")) return;

        // Batalkan kematian asli supaya layar "You Died" tidak muncul
        e.setCancelled(true);
        e.setReviveHealth(20);
        if (dihukum(p) || animasi.contains(p.getUniqueId())) {
            getServer().getScheduler().runTask(this, () -> {
                if (p.isOnline() && p.getWorld().equals(penjara)) pindah(p, titikPenjara());
            });
            return;
        }

        if (getConfig().getBoolean("jatuhkan-barang")) {
            for (ItemStack item : p.getInventory().getContents()) {
                if (item != null && !item.getType().isAir()) {
                    p.getWorld().dropItemNaturally(p.getLocation(), item);
                }
            }
            p.getInventory().clear();
        }
        catatHukuman(p, lamaDefault());
        animasi.add(p.getUniqueId());
        getServer().getScheduler().runTask(this, () -> mulaiAnimasi(p));
    }

    private void mulaiAnimasi(Player p) {
        if (!p.isOnline()) return;
        p.leaveVehicle();
        p.setFireTicks(0);
        p.setFallDistance(0);
        p.setGravity(false);
        p.setVelocity(new Vector());
        // Kalau mati di void, angkat ke tempat yang kelihatan
        if (p.getLocation().getY() < p.getWorld().getMinHeight() + 5) {
            Location l = p.getLocation();
            l.setY(p.getWorld().getMinHeight() + 10);
            pindah(p, l);
        }
        kedip(p, Math.max(1, getConfig().getInt("jumlah-kedip", 3)));
    }

    private void kedip(Player p, int jumlah) {
        String glyph = getConfig().getString("glyph-layar-hitam", "");
        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!p.isOnline()) {
                    cancel();
                    return;
                }
                // Siklus 30 tick: tutup mata 8 tick, lalu buka
                if (t / 30 >= jumlah) {
                    cancel();
                    portalTarik(p);
                    return;
                }
                if (t % 30 == 0) {
                    p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 40, 0, false, false));
                    p.playSound(p.getLocation(), Sound.ENTITY_WARDEN_HEARTBEAT, 1f, 1f);
                    if (!glyph.isEmpty()) {
                        p.showTitle(Title.title(Component.text(glyph), Component.empty(),
                                Title.Times.times(Duration.ofMillis(150), Duration.ofMillis(200),
                                        Duration.ofMillis(250))));
                    }
                } else if (t % 30 == 8) {
                    p.removePotionEffect(PotionEffectType.BLINDNESS);
                }
                t++;
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void portalTarik(Player p) {
        Vector arah = p.getLocation().getDirection().setY(0);
        if (arah.lengthSquared() < 0.01) arah = new Vector(0, 0, 1);
        arah.normalize();
        Location portal = p.getLocation().add(arah.clone().multiply(4)).add(0, 1.2, 0);
        Vector samping = new Vector(-arah.getZ(), 0, arah.getX());
        p.playSound(portal, Sound.BLOCK_PORTAL_TRIGGER, 0.7f, 1f);

        ItemDisplay tampil = buatPortal(portal, p.getLocation().getYaw() + 180, 0);

        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!p.isOnline()) {
                    if (tampil != null) tampil.remove();
                    cancel();
                    return;
                }
                double besar = Math.min(1.0, t / 30.0);
                if (t <= 30) ukuran(tampil, (float) Math.max(0.05, besar));
                for (int i = 0; i < 32; i++) {
                    double s = Math.PI * 2 * i / 32 + t * 0.1;
                    Location titik = portal.clone()
                            .add(samping.clone().multiply(Math.cos(s) * 1.3 * besar))
                            .add(0, Math.sin(s) * 1.8 * besar, 0);
                    portal.getWorld().spawnParticle(Particle.WITCH, titik, 1, 0, 0, 0, 0);
                }
                portal.getWorld().spawnParticle(Particle.REVERSE_PORTAL, portal, 25, 0.4, 0.7, 0.4, 0.02);

                // 30 tick pertama portal membesar, setelah itu menarik
                if (t > 30) {
                    Vector tarik = portal.toVector().subtract(p.getLocation().add(0, 1, 0).toVector());
                    if (tarik.length() < 0.8 || t > 100) {
                        if (tampil != null) tampil.remove();
                        cancel();
                        masukPenjara(p);
                        return;
                    }
                    p.setVelocity(tarik.normalize().multiply(0.25));
                }
                t++;
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    /** Portal 3D dari resource pack. Matikan dengan portal-3d: false di config. */
    private ItemDisplay buatPortal(Location l, float yaw, float pitch) {
        if (!getConfig().getBoolean("portal-3d", true)) return null;
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        meta.setItemModel(new NamespacedKey("hukuman", "portal"));
        item.setItemMeta(meta);
        Location tempat = l.clone();
        tempat.setYaw(yaw);
        tempat.setPitch(pitch);
        return tempat.getWorld().spawn(tempat, ItemDisplay.class, d -> {
            d.setItemStack(item);
            d.setPersistent(false);
            d.setBrightness(new org.bukkit.entity.Display.Brightness(15, 15));
            ukuran(d, 0.05f);
        });
    }

    private void ukuran(ItemDisplay d, float s) {
        if (d == null) return;
        d.setTransformation(new Transformation(new Vector3f(), new Quaternionf(),
                new Vector3f(2.6f * s, 3.2f * s, 2.6f * s), new Quaternionf()));
    }

    private void masukPenjara(Player p) {
        animasi.remove(p.getUniqueId());
        p.setGravity(true);
        p.setVelocity(new Vector());
        p.removePotionEffect(PotionEffectType.BLINDNESS);
        pindah(p, titikPenjara());
        p.setGameMode(GameMode.ADVENTURE);
        p.setHealth(20);
        p.setFoodLevel(20);
        p.playSound(p.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 0.6f);
        p.showTitle(Title.title(Component.text("KAMU DIHUKUM", NamedTextColor.DARK_RED),
                Component.text("Tunggu sampai waktunya habis", NamedTextColor.GRAY)));
    }

    // ---------- Waktu & bebas ----------

    private void hitungMundur() {
        penjara.setTime(18000);
        boolean berubah = false;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!dihukum(p) || animasi.contains(p.getUniqueId())) continue;
            int s = sisa(p);
            if (s <= 0) {
                bebaskan(p);
                continue;
            }
            if (!p.getWorld().equals(penjara)) pindah(p, titikPenjara());

            data.set(p.getUniqueId() + ".sisa", s - 1);
            berubah = true;

            int total = Math.max(1, data.getInt(p.getUniqueId() + ".total", s));
            BossBar b = bar.computeIfAbsent(p.getUniqueId(), id -> BossBar.bossBar(
                    Component.empty(), 1f, BossBar.Color.RED, BossBar.Overlay.PROGRESS));
            b.name(Component.text(String.format("Sisa hukuman %02d:%02d:%02d",
                    s / 3600, s / 60 % 60, s % 60), NamedTextColor.RED));
            b.progress(Math.max(0f, Math.min(1f, (float) s / total)));
            p.showBossBar(b);
        }
        if (berubah) simpan();
    }

    private void hapusBar(Player p) {
        BossBar b = bar.remove(p.getUniqueId());
        if (b != null) p.hideBossBar(b);
    }

    private void lingkaran(Location tengah) {
        for (int i = 0; i < 32; i++) {
            double s = Math.PI * 2 * i / 32;
            tengah.getWorld().spawnParticle(Particle.WITCH,
                    tengah.clone().add(Math.cos(s) * 1.4, 0, Math.sin(s) * 1.4), 2, 0, 0, 0, 0);
        }
        tengah.getWorld().spawnParticle(Particle.REVERSE_PORTAL, tengah, 30, 0.5, 0.05, 0.5, 0.02);
    }

    private Location tujuan(Player p) {
        if ("respawn".equalsIgnoreCase(getConfig().getString("tujuan-bebas"))) {
            Location l = p.getRespawnLocation();
            if (l != null && !l.getWorld().equals(penjara)) return l;
        }
        World w = Bukkit.getWorld(getConfig().getString("world-utama", "world"));
        if (w == null) w = Bukkit.getWorlds().get(0);
        return w.getSpawnLocation().add(0.5, 0, 0.5);
    }

    private void bebaskan(Player p) {
        animasi.add(p.getUniqueId());
        hapusBar(p);
        if (!p.getWorld().equals(penjara)) pindah(p, titikPenjara());
        p.showTitle(Title.title(Component.text("BEBAS", NamedTextColor.GREEN), Component.empty()));
        p.playSound(p.getLocation(), Sound.BLOCK_PORTAL_TRIGGER, 0.7f, 1.4f);

        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!p.isOnline()) {
                    cancel();
                    return;
                }
                if (t < 40) {
                    // Portal terbuka di bawah kaki
                    lingkaran(p.getLocation().add(0, 0.1, 0));
                } else if (t == 40) {
                    p.setGravity(false);
                } else if (t < 55) {
                    // Terlihat tersedot ke bawah
                    lingkaran(p.getLocation().add(0, 1, 0));
                    p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 30, 0, false, false));
                } else {
                    cancel();
                    keluar(p);
                    return;
                }
                t++;
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void keluar(Player p) {
        Location bawah = tujuan(p);
        Location atas = bawah.clone();
        // Naik sampai 10 blok selama ruangnya kosong
        for (int i = 1; i <= 10; i++) {
            Block kaki = bawah.clone().add(0, i, 0).getBlock();
            if (!kaki.isPassable() || !kaki.getRelative(0, 1, 0).isPassable()) break;
            atas = bawah.clone().add(0, i, 0);
        }

        String k = p.getUniqueId().toString();
        GameMode gm = GameMode.valueOf(data.getString(k + ".gamemode", "SURVIVAL"));
        data.set(k, null);
        simpan();

        p.setGravity(true);
        p.removePotionEffect(PotionEffectType.BLINDNESS);
        p.addPotionEffect(new PotionEffect(PotionEffectType.SLOW_FALLING, 160, 0, false, false));
        pindah(p, atas);
        p.setGameMode(gm);
        p.setFallDistance(0);
        animasi.remove(p.getUniqueId());

        Location portal = atas.clone().add(0, 2.5, 0);
        ItemDisplay tampil = buatPortal(portal, 0, 90);
        ukuran(tampil, 1f);
        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                lingkaran(portal);
                if (++t >= 40) {
                    if (tampil != null) tampil.remove();
                    cancel();
                }
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void pindah(Player p, Location l) {
        teleportPlugin = true;
        try {
            p.teleport(l);
            p.setFallDistance(0);
        } finally {
            teleportPlugin = false;
        }
    }

    // ---------- Penjagaan ----------

    private boolean terkunci(Player p) {
        return dihukum(p) || animasi.contains(p.getUniqueId());
    }

    @EventHandler
    public void jatuh(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        if (!dihukum(p) || animasi.contains(p.getUniqueId())) return;
        if (p.getWorld().equals(penjara) && e.getTo().getY() < 45) {
            getServer().getScheduler().runTask(this, () -> {
                if (p.isOnline()) pindah(p, titikPenjara());
            });
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void damage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && terkunci(p)) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void teleport(PlayerTeleportEvent e) {
        if (!teleportPlugin && terkunci(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void command(PlayerCommandPreprocessEvent e) {
        if (terkunci(e.getPlayer()) && !e.getPlayer().hasPermission("hukumanmati.admin")) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(Component.text("Command dikunci selama hukuman.", NamedTextColor.RED));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void pecah(BlockBreakEvent e) {
        if (terkunci(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void pasang(BlockPlaceEvent e) {
        if (terkunci(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void buang(PlayerDropItemEvent e) {
        if (terkunci(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void spawn(CreatureSpawnEvent e) {
        if (e.getLocation().getWorld().equals(penjara)
                && e.getSpawnReason() != CreatureSpawnEvent.SpawnReason.CUSTOM) e.setCancelled(true);
    }

    @EventHandler
    public void masukServer(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (dihukum(p)) {
            p.setGravity(true);
            getServer().getScheduler().runTaskLater(this, () -> {
                if (p.isOnline() && dihukum(p) && !animasi.contains(p.getUniqueId())) {
                    pindah(p, titikPenjara());
                    p.setGameMode(GameMode.ADVENTURE);
                }
            }, 5L);
        }
    }

    @EventHandler
    public void keluarServer(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        if (animasi.remove(p.getUniqueId())) p.setGravity(true);
        hapusBar(p);
        simpan();
    }

    // ---------- Command ----------

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (!s.hasPermission("hukumanmati.admin")) {
            s.sendMessage("Tidak punya izin.");
            return true;
        }
        String sub = a.length > 0 ? a[0].toLowerCase(Locale.ROOT) : "";
        if (sub.equals("reload")) {
            reloadConfig();
            s.sendMessage("Config dimuat ulang.");
            return true;
        }
        if (sub.equals("setwaktu") && a.length == 2) {
            if (bacaWaktu(a[1]) < 0) {
                s.sendMessage("Format salah. Contoh: 30s, 10m, 2h, 1d");
                return true;
            }
            getConfig().set("lama-hukuman", a[1]);
            saveConfig();
            s.sendMessage("Lama hukuman sekarang " + a[1]);
            return true;
        }
        if (a.length >= 2) {
            Player p = Bukkit.getPlayerExact(a[1]);
            if (p == null) {
                s.sendMessage("Player tidak online.");
                return true;
            }
            if (sub.equals("cek")) {
                s.sendMessage(dihukum(p) ? "Sisa " + sisa(p) + " detik" : "Tidak sedang dihukum.");
                return true;
            }
            if (sub.equals("bebas")) {
                if (!dihukum(p) || animasi.contains(p.getUniqueId())) {
                    s.sendMessage("Tidak sedang dihukum atau masih animasi.");
                    return true;
                }
                data.set(p.getUniqueId() + ".sisa", 0);
                simpan();
                s.sendMessage(p.getName() + " dibebaskan.");
                return true;
            }
            if (sub.equals("beri")) {
                int d = a.length >= 3 ? bacaWaktu(a[2]) : lamaDefault();
                if (d < 0 || animasi.contains(p.getUniqueId())) {
                    s.sendMessage("Waktu salah atau player masih animasi.");
                    return true;
                }
                boolean baru = !dihukum(p);
                catatHukuman(p, d);
                if (baru) {
                    animasi.add(p.getUniqueId());
                    mulaiAnimasi(p);
                }
                s.sendMessage(p.getName() + " dihukum " + d + " detik.");
                return true;
            }
        }
        s.sendMessage("/hukuman setwaktu <10m> | beri <player> [waktu] | bebas <player> | cek <player> | reload");
        return true;
    }
}
