package de.pbil.client;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Server-Helfer (HugoSMP/Donut-Stil): Ancient Debris ab 20 Bloecken sehen, Spawner melden, Spieler-Alarm. */
final class DonutModules {
    static void register(List<Module> list) {
        list.add(new NetheriteFinder());
        list.add(new SpawnerNotifier());
        list.add(new PlayerDetection());
        list.add(new SchematicBuilder());
    }

    static final class NetheriteFinder extends RenderModules.BlockScanner {
        private final Set<BlockPos> seen = new HashSet<>();

        NetheriteFinder() {
            super("Netherite Finder", Category.DONUT, "Ancient Debris im Umkreis (Standard 20 Bloecke) markieren und melden");
        }

        @Override
        boolean matches(BlockState s) {
            return s.is(Blocks.ANCIENT_DEBRIS);
        }

        @Override
        int color(BlockState s) {
            return 0xFFE08A3B;
        }

        @Override
        void onScan(List<BlockPos> list) {
            Util.announce(seen, list, "Ancient Debris");
        }

        @Override
        public void onDisable() {
            super.onDisable();
            seen.clear();
        }
    }

    static final class SpawnerNotifier extends RenderModules.BlockScanner {
        private final Set<BlockPos> seen = new HashSet<>();

        SpawnerNotifier() {
            super("Spawner Notifier", Category.DONUT, "Meldet Spawner im Chat und markiert sie");
        }

        @Override
        boolean matches(BlockState s) {
            return s.is(Blocks.SPAWNER);
        }

        @Override
        int color(BlockState s) {
            return 0xFFFF3B3B;
        }

        @Override
        void onScan(List<BlockPos> list) {
            Util.announce(seen, list, "Spawner");
        }

        @Override
        public void onDisable() {
            super.onDisable();
            seen.clear();
        }
    }

    /** Zeigt statt der genauen Position 2 Chunks (Nachbarn): in einem davon steht der Gegner. */
    static final class PlayerDetection extends Module {
        private final Setting range = num("Abstand", 96, 16, 256, 16);
        private final Setting chat = bool("Chat-Meldung", true);
        private final Setting world = bool("Chunks in der Welt", true);
        private final Set<String> inside = new HashSet<>();

        PlayerDetection() {
            super("Player Detection", Category.DONUT, "Zeigt 2 Chunks - in einem davon ist der Gegner");
        }

        private static int chunk(double v) {
            return Math.floorDiv((int) Math.floor(v), 16);
        }

        /** {cx1, cz1, cx2, cz2}: Chunk des Spielers + der Nachbar-Chunk, dem er naeher ist. */
        private static int[] pair(Entity e) {
            int cx = chunk(e.getX()), cz = chunk(e.getZ());
            double lx = e.getX() - cx * 16, lz = e.getZ() - cz * 16;
            double dx = Math.min(lx, 16 - lx), dz = Math.min(lz, 16 - lz);
            if (dx <= dz) {
                return new int[] {cx, cz, lx < 8 ? cx - 1 : cx + 1, cz};
            }
            return new int[] {cx, cz, cx, lz < 8 ? cz - 1 : cz + 1};
        }

        @Override
        public void onTick() {
            Set<String> now = new HashSet<>();
            for (Entity e : Util.entities(x -> x instanceof Player && x.isAlive())) {
                if (mc.player.distanceTo(e) <= range.get()) {
                    String n = e.getName().getString();
                    now.add(n);
                    if (chat.on() && !inside.contains(n)) {
                        int[] c = pair(e);
                        Util.say(n + " in der Naehe: Chunk " + c[0] + "/" + c[1] + " oder Chunk " + c[2] + "/" + c[3]);
                    }
                }
            }
            inside.clear();
            inside.addAll(now);
        }

        @Override
        public void onRender(GuiGraphics g, float pt) {
            Proj pr = Draw.proj(pt);
            int minY = mc.level.dimensionType().minY();
            int maxY = minY + mc.level.dimensionType().height();
            int y = 28;
            for (Entity e : Util.entities(x -> x instanceof Player && x.isAlive() && mc.player.distanceTo(x) <= range.get())) {
                int[] c = pair(e);
                String t = e.getName().getString() + ":  Chunk " + c[0] + "/" + c[1] + "  oder  Chunk " + c[2] + "/" + c[3];
                g.drawString(mc.font, t, 4, y, 0xFFFF9F43, true);
                y += 10;
                if (pr != null && world.on()) {
                    Draw.column(g, pr, c[0] * 16, c[1] * 16, c[0] * 16 + 16, c[1] * 16 + 16, minY, maxY, 0xFFFF9F43);
                    Draw.column(g, pr, c[2] * 16, c[3] * 16, c[2] * 16 + 16, c[3] * 16 + 16, minY, maxY, 0xFFFFD43B);
                }
            }
        }

        @Override
        public void onDisable() {
            inside.clear();
        }
    }

    /**
     * Auto Schematic Builder: baut Plaene aus config/pbil_schematics/*.txt Block fuer Block.
     * Zeilen:  "x y z block"  oder  "fill x1 y1 z1 x2 y2 z2 block"  (relativ zum Ursprung). Bloecke in die Hotbar legen.
     */
    static final class SchematicBuilder extends Module {
        private final Setting file = num("Plan Nr.", 1, 1, 20, 1);
        private final Setting reach = num("Reichweite", 4.5, 2.0, 5.5, 0.5);
        private final Setting perTick = num("Bloecke pro Tick", 1, 1, 4, 1);
        private final Setting delay = num("Pause (Ticks)", 1, 0, 10, 1);
        private final java.util.List<Object[]> todo = new java.util.ArrayList<>();
        private BlockPos origin;
        private BlockPos c1;
        private int wait;
        private String status = "";

        SchematicBuilder() {
            super("Schematic Builder", Category.DONUT, "Baut einen Plan aus config/pbil_schematics automatisch");
            action("Ursprung hier setzen", () -> {
                origin = mc.player.blockPosition();
                load();
            });
            action("Plan neu laden", this::load);
            action("1. Ecke = hier", () -> c1 = mc.player.blockPosition().below());
            action("2. Ecke = hier + Bereich als Plan speichern", this::copy);
        }

        /** Kopiert alle Bloecke zwischen den zwei Ecken in eine neue Plan-Datei (Block-IDs, ohne Zustaende). */
        private void copy() {
            if (c1 == null) {
                Util.say("Zuerst 1. Ecke setzen");
                return;
            }
            BlockPos c2 = mc.player.blockPosition().below();
            int x0 = Math.min(c1.getX(), c2.getX()), x1 = Math.max(c1.getX(), c2.getX());
            int y0 = Math.min(c1.getY(), c2.getY()), y1 = Math.max(c1.getY(), c2.getY());
            int z0 = Math.min(c1.getZ(), c2.getZ()), z1 = Math.max(c1.getZ(), c2.getZ());
            if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 20000) {
                Util.say("Bereich zu gross (max 20000 Bloecke)");
                return;
            }
            StringBuilder sb = new StringBuilder("# kopierter Bereich\n");
            int n = 0;
            for (int y = y0; y <= y1; y++) {
                for (int x = x0; x <= x1; x++) {
                    for (int z = z0; z <= z1; z++) {
                        var st = mc.level.getBlockState(new BlockPos(x, y, z));
                        if (!st.isAir()) {
                            sb.append(x - x0).append(' ').append(y - y0).append(' ').append(z - z0).append(' ')
                                .append(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(st.getBlock())).append('\n');
                            n++;
                        }
                    }
                }
            }
            try {
                java.nio.file.Files.createDirectories(dir());
                String name = "kopie_" + (System.currentTimeMillis() / 1000) + ".txt";
                java.nio.file.Files.writeString(dir().resolve(name), sb.toString());
                Util.say(n + " Bloecke gespeichert als " + name + " (Plan Nr. so waehlen, dass die Datei passt)");
            } catch (java.io.IOException ex) {
                Util.say("Speichern fehlgeschlagen");
            }
        }

        private static java.nio.file.Path dir() {
            return net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("pbil_schematics");
        }

        private void load() {
            todo.clear();
            try {
                java.nio.file.Path d = dir();
                java.nio.file.Files.createDirectories(d);
                java.nio.file.Path ex = d.resolve("beispiel.txt");
                if (!java.nio.file.Files.exists(ex)) {
                    java.nio.file.Files.writeString(ex, String.join("\n",
                        "# Zeilen: x y z block   oder   fill x1 y1 z1 x2 y2 z2 block   (relativ zum Ursprung)",
                        "# Block fuer Block von unten nach oben, Material in die Hotbar legen",
                        "fill 0 0 0 4 0 4 minecraft:cobblestone",
                        "fill 0 1 0 4 3 0 minecraft:stone_bricks",
                        "fill 0 1 4 4 3 4 minecraft:stone_bricks",
                        "fill 0 1 0 0 3 4 minecraft:stone_bricks",
                        "fill 4 1 0 4 3 4 minecraft:stone_bricks",
                        "fill 0 4 0 4 4 4 minecraft:oak_planks", ""));
                }
                java.util.List<java.nio.file.Path> files;
                try (var st = java.nio.file.Files.list(d)) {
                    files = st.filter(f -> f.toString().endsWith(".txt")).sorted().toList();
                }
                if (files.isEmpty()) {
                    status = "keine Plaene";
                    return;
                }
                java.nio.file.Path f = files.get(Math.min(files.size(), file.asInt()) - 1);
                for (String line : java.nio.file.Files.readAllLines(f)) {
                    line = line.trim();
                    if (line.isEmpty() || line.startsWith("#")) {
                        continue;
                    }
                    String[] t = line.split("\\s+");
                    try {
                        if (t[0].equalsIgnoreCase("fill") && t.length >= 8) {
                            int[] v = new int[6];
                            for (int i = 0; i < 6; i++) {
                                v[i] = Integer.parseInt(t[i + 1]);
                            }
                            net.minecraft.world.level.block.Block b = block(t[7]);
                            for (int y = Math.min(v[1], v[4]); y <= Math.max(v[1], v[4]); y++) {
                                for (int x = Math.min(v[0], v[3]); x <= Math.max(v[0], v[3]); x++) {
                                    for (int z = Math.min(v[2], v[5]); z <= Math.max(v[2], v[5]); z++) {
                                        todo.add(new Object[] {new BlockPos(x, y, z), b});
                                    }
                                }
                            }
                        } else if (t.length >= 4) {
                            todo.add(new Object[] {new BlockPos(Integer.parseInt(t[0]), Integer.parseInt(t[1]), Integer.parseInt(t[2])), block(t[3])});
                        }
                    } catch (RuntimeException ex2) {
                        // fehlerhafte Zeile ueberspringen
                    }
                }
                todo.sort(java.util.Comparator.comparingInt(o -> ((BlockPos) o[0]).getY()));
                status = f.getFileName() + ": " + todo.size() + " Bloecke";
                Util.say("Plan geladen: " + status);
            } catch (java.io.IOException ex) {
                status = "Fehler beim Laden";
            }
        }

        private static net.minecraft.world.level.block.Block block(String id) {
            return net.minecraft.core.registries.BuiltInRegistries.BLOCK.getValue(
                net.minecraft.resources.Identifier.parse(id.contains(":") ? id : "minecraft:" + id));
        }

        @Override
        public void onEnable() {
            if (mc.player == null) {
                return;
            }
            if (origin == null) {
                origin = mc.player.blockPosition();
            }
            load();
        }

        @Override
        public void onDisable() {
            todo.clear();
        }

        @Override
        public void onTick() {
            if (origin == null || todo.isEmpty()) {
                return;
            }
            if (wait > 0) {
                wait--;
                return;
            }
            int placed = 0;
            var it = todo.iterator();
            int checked = 0;
            while (it.hasNext() && placed < perTick.asInt() && checked++ < 400) {
                Object[] o = it.next();
                BlockPos p = origin.offset((BlockPos) o[0]);
                net.minecraft.world.level.block.Block want = (net.minecraft.world.level.block.Block) o[1];
                if (mc.level.getBlockState(p).is(want)) {
                    it.remove();
                    continue;
                }
                if (!mc.level.getBlockState(p).canBeReplaced()
                    || mc.player.getEyePosition().distanceTo(Vec3.atCenterOf(p)) > reach.get()) {
                    continue;
                }
                int slot = Util.hotbarSlot(want.asItem());
                if (slot < 0) {
                    status = "fehlt: " + want.getName().getString();
                    continue;
                }
                for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
                    BlockPos n = p.relative(d);
                    if (mc.level.getBlockState(n).isAir() || mc.level.getBlockState(n).canBeReplaced()) {
                        continue;
                    }
                    int old = mc.player.getInventory().getSelectedSlot();
                    mc.player.getInventory().setSelectedSlot(slot);
                    net.minecraft.world.phys.BlockHitResult hit = new net.minecraft.world.phys.BlockHitResult(
                        Vec3.atCenterOf(n).add(new Vec3(d.getOpposite().getStepX(), d.getOpposite().getStepY(), d.getOpposite().getStepZ()).scale(0.5)),
                        d.getOpposite(), n, false);
                    mc.gameMode.useItemOn(mc.player, net.minecraft.world.InteractionHand.MAIN_HAND, hit);
                    mc.player.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
                    mc.player.getInventory().setSelectedSlot(old);
                    placed++;
                    break;
                }
            }
            if (placed > 0) {
                wait = delay.asInt();
            }
            if (todo.isEmpty()) {
                Util.say("Schematic fertig!");
            }
        }

        @Override
        public void onRender(GuiGraphics g, float pt) {
            if (!todo.isEmpty()) {
                g.drawString(mc.font, "Schematic: noch " + todo.size() + " Bloecke  " + status, 4, 100, 0xFFFF9F43, true);
            }
        }
    }

    private DonutModules() {
    }
}
