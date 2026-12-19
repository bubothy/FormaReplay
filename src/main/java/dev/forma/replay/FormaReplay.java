package dev.forma.replay;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerQuitEvent;
import java.util.*;
import java.io.*;
import java.nio.file.*;
import java.util.zip.*;
import java.util.concurrent.*;

public final class FormaReplay extends JavaPlugin implements Listener {
    private record Pose(UUID world, String name, double x, double y, double z, float yaw, float pitch) {}
    private record Frame(Map<UUID, Pose> poses) {}
    private static final int MAX_FRAMES = 6000, MAX_PLAYERS = 100;
    private final List<Frame> recording = new ArrayList<>();
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Set<UUID> loading = new HashSet<>();
    private final ExecutorService disk = Executors.newSingleThreadExecutor();
    private boolean active;
    private Path folder;
    private static final class Session {
        final List<Frame> frames;
        final Map<UUID, ArmorStand> actors = new HashMap<>();
        double cursor, speed = 1;
        boolean paused;
        Session(List<Frame> frames) { this.frames = frames; }
    }
    @Override public void onEnable() {
        folder = getDataFolder().toPath().resolve("recordings");
        try { Files.createDirectories(folder); } catch(IOException e) { throw new UncheckedIOException(e); }
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 1, 2);
    }
    @Override public void onDisable() {
        if(active) save(null);
        sessions.values().forEach(this::clear);
        sessions.clear();
        disk.shutdown();
        try { if(!disk.awaitTermination(5, TimeUnit.SECONDS)) disk.shutdownNow(); }
        catch(InterruptedException e) { disk.shutdownNow(); Thread.currentThread().interrupt(); }
    }
    @EventHandler public void quit(PlayerQuitEvent e) { exit(e.getPlayer().getUniqueId()); }
    private void exit(UUID id) {
        loading.remove(id);
        Session s = sessions.remove(id);
        if(s != null) clear(s);
    }
    private void clear(Session s) { s.actors.values().forEach(Entity::remove); s.actors.clear(); }
    private void tick() {
        if(active) {
            Map<UUID, Pose> poses = new HashMap<>();
            for(Player p : Bukkit.getOnlinePlayers()) {
                if(poses.size() >= MAX_PLAYERS) break;
                Location l = p.getLocation();
                poses.put(p.getUniqueId(), new Pose(p.getWorld().getUID(), p.getName(), l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch()));
            }
            recording.add(new Frame(Map.copyOf(poses)));
            if(recording.size() >= MAX_FRAMES) save(null);
        }
        for(var entry : sessions.entrySet()) {
            Session s = entry.getValue();
            Player viewer = Bukkit.getPlayer(entry.getKey());
            if(viewer == null || s.frames.isEmpty()) continue;
            int index = Math.min(s.frames.size()-1, (int)s.cursor);
            Frame f = s.frames.get(index);
            s.actors.entrySet().removeIf(a -> {
                Pose pose = f.poses.get(a.getKey());
                if(pose == null || !pose.world.equals(viewer.getWorld().getUID()) || !a.getValue().isValid()) { a.getValue().remove(); return true; }
                return false;
            });
            for(var actor : f.poses.entrySet()) {
                Pose p = actor.getValue();
                if(!p.world.equals(viewer.getWorld().getUID())) continue;
                Location l = new Location(viewer.getWorld(), p.x,p.y,p.z,p.yaw,p.pitch);
                if(!l.getWorld().isChunkLoaded(l.getBlockX() >> 4,l.getBlockZ() >> 4)) continue;
                ArmorStand stand = s.actors.computeIfAbsent(actor.getKey(), k -> {
                    ArmorStand a = l.getWorld().spawn(l, ArmorStand.class, entity -> {
                        entity.setGravity(false); entity.setMarker(true); entity.setInvulnerable(true);
                        entity.setPersistent(false); entity.setVisibleByDefault(false);
                        entity.setCustomName(p.name); entity.setCustomNameVisible(true);
                    });
                    viewer.showEntity(this,a);
                    return a;
                });
                stand.teleport(l);
            }
            if(!s.paused) s.cursor = Math.min(s.frames.size()-1,s.cursor+s.speed);
        }
    }
    private void save(CommandSender sender) {
        active = false;
        List<Frame> frames = List.copyOf(recording); recording.clear();
        if(frames.isEmpty()) return;
        String id = UUID.randomUUID().toString();
        disk.execute(() -> {
            Path tmp = folder.resolve(id+".tmp");
            try {
                try(DataOutputStream out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(tmp)))) {
                    out.writeInt(0x46525031); out.writeInt(frames.size());
                    for(Frame f : frames) {
                        out.writeInt(f.poses.size());
                        for(var e : f.poses.entrySet()) {
                            Pose p=e.getValue(); out.writeUTF(e.getKey().toString()); out.writeUTF(p.world.toString()); out.writeUTF(p.name);
                            out.writeDouble(p.x); out.writeDouble(p.y); out.writeDouble(p.z); out.writeFloat(p.yaw); out.writeFloat(p.pitch);
                        }
                    }
                }
                Files.move(tmp,folder.resolve(id+".frp"),StandardCopyOption.ATOMIC_MOVE);
                getLogger().info("Saved replay "+id);
            } catch(IOException e) { getLogger().warning("Replay save failed: "+e); }
        });
        if(sender != null) sender.sendMessage("Saving replay "+id);
    }
    private List<Frame> read(String id) throws IOException {
        List<Frame> frames = new ArrayList<>();
        try(DataInputStream in = new DataInputStream(new GZIPInputStream(Files.newInputStream(folder.resolve(id+".frp"))))) {
            if(in.readInt()!=0x46525031) throw new IOException("Unknown format");
            int n=in.readInt(); if(n<1 || n>MAX_FRAMES) throw new IOException("Invalid frame count");
            for(int i=0;i<n;i++) {
                int count=in.readInt(); if(count<0 || count>MAX_PLAYERS) throw new IOException("Invalid actor count");
                Map<UUID,Pose> poses=new HashMap<>();
                for(int j=0;j<count;j++) {
                    UUID actor=UUID.fromString(in.readUTF());
                    poses.put(actor,new Pose(UUID.fromString(in.readUTF()),in.readUTF(),in.readDouble(),in.readDouble(),in.readDouble(),in.readFloat(),in.readFloat()));
                }
                frames.add(new Frame(Map.copyOf(poses)));
            }
        }
        return List.copyOf(frames);
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if(!sender.hasPermission("formareplay.use")) return true;
        String action=args.length==0?"help":args[0].toLowerCase(Locale.ROOT);
        switch(action) {
            case "start" -> { if(active) sender.sendMessage("Already recording."); else { recording.clear(); active=true; sender.sendMessage("Recording started."); } }
            case "stop" -> { if(active) save(sender); else sender.sendMessage("No active recording."); }
            case "list" -> {
                disk.execute(() -> {
                    try(var stream=Files.list(folder)) {
                        List<String> ids=stream.filter(p->p.toString().endsWith(".frp")).limit(30).map(p->p.getFileName().toString().replace(".frp","")).toList();
                        Bukkit.getScheduler().runTask(this,()->sender.sendMessage(ids.isEmpty()?"No recordings.":String.join("\n",ids)));
                    } catch(IOException e) { getLogger().warning(e.toString()); }
                });
            }
            case "watch" -> {
                if(!(sender instanceof Player p) || args.length!=2) { sender.sendMessage("/replay watch <id>"); break; }
                String id;
                try { id=UUID.fromString(args[1]).toString(); } catch(IllegalArgumentException e) { sender.sendMessage("Invalid replay ID."); break; }
                UUID viewer=p.getUniqueId();
                if(loading.contains(viewer) || sessions.size()+loading.size()>=8) { sender.sendMessage("Playback capacity reached."); break; }
                exit(viewer); loading.add(viewer);
                disk.execute(()-> {
                    try {
                        List<Frame> frames=read(id);
                        Bukkit.getScheduler().runTask(this,()-> {
                            if(!loading.remove(viewer) || !p.isOnline()) return;
                            sessions.put(viewer,new Session(frames)); p.sendMessage("Replay loaded. Visit the recorded area to view actors.");
                        });
                    } catch(Exception e) {
                        Bukkit.getScheduler().runTask(this,()-> { loading.remove(viewer); p.sendMessage("Unable to load replay."); });
                    }
                });
            }
            case "exit","pause","speed","seek" -> {
                if(!(sender instanceof Player p)) break;
                UUID id=p.getUniqueId(); Session s=sessions.get(id);
                if(action.equals("exit")) { exit(id); p.sendMessage("Replay closed."); break; }
                if(s==null) { p.sendMessage("No replay loaded."); break; }
                if(action.equals("pause")) { s.paused=!s.paused; p.sendMessage(s.paused?"Paused":"Playing"); break; }
                try {
                    double value=Double.parseDouble(args[1]); if(!Double.isFinite(value)) throw new IllegalArgumentException();
                    if(action.equals("speed")) s.speed=Math.max(.25,Math.min(4,value));
                    else s.cursor=Math.max(0,Math.min(s.frames.size()-1,value*10));
                    p.sendMessage("Playback updated.");
                } catch(RuntimeException e) { p.sendMessage("Enter a valid number."); }
            }
            default -> sender.sendMessage("/replay start | stop | list | watch <id> | pause | speed <value> | seek <seconds> | exit");
        }
        return true;
    }
}
