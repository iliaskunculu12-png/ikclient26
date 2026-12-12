package de.ik;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

public class IkClient implements ClientModInitializer {
    private static final String[] TITLES = {"Bewegung", "Finder", "Sehen", "Spieler", "Optionen"};
    private static final String[][] MODULES = {
            {"Fliegen", "Auto-Sprint"}, {"Stash Finder", "Base Finder"},
            {"X-Ray", "Tracer"}, {"Schutz", "Nachtsicht"}};
    private final boolean[][] on = new boolean[4][2];

    private int speed = 1, radius = 24, stashMin = 8, baseMin = 2;
    private boolean diamond = true, debris = true, emerald = true, iron = false, gold = false, save = true;

    private int ticks;
    private final List<Mark> ores = new ArrayList<>();
    private final List<Mark> storage = new ArrayList<>();
    private final Set<String> reported = new HashSet<>();

    private record Mark(BlockPos pos, int color) {}

    @Override
    public void onInitializeClient() {
        var category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("ikclient", "main"));
        KeyMapping menu = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("Ik Menue", InputConstants.KEY_RSHIFT, category));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (mc.player == null || mc.level == null) {
                ores.clear(); storage.clear(); reported.clear();
                return;
            }
            while (menu.consumeClick()) mc.gui.setScreen(new Menu());

            var abilities = mc.player.getAbilities();
            if (on[0][0]) {
                abilities.mayfly = true;
                abilities.setFlyingSpeed(0.05f * speed);
            }
            if (on[0][1] && mc.options.keyUp.isDown()) mc.player.setSprinting(true);

            if (ticks++ % 40 == 0) {
                ores.clear();
                storage.clear();
                if (on[2][0]) scanOres(mc);
                if (on[1][0] || on[1][1]) scanChunks(mc);
            }

            try (var ignored = mc.collectPerTickGizmos()) {
                for (Mark m : ores) box(m);
                Vec3 start = mc.player.getEyePosition().add(mc.player.getViewVector(1f));
                for (Mark m : storage) {
                    box(m);
                    if (on[2][1]) Gizmos.line(start, Vec3.atCenterOf(m.pos()), m.color()).setAlwaysOnTop();
                }
            }
        });
    }

    private static void box(Mark m) {
        Gizmos.cuboid(m.pos(), GizmoStyle.stroke(m.color())).setAlwaysOnTop();
    }

    private void toggle(Minecraft mc, int c, int r) {
        boolean now = on[c][r] = !on[c][r];
        if (c == 0 && r == 0 && !now && !mc.player.isCreative() && !mc.player.isSpectator()) {
            var a = mc.player.getAbilities();
            a.mayfly = false;
            a.flying = false;
            a.setFlyingSpeed(0.05f);
        }
        if (c == 3) { // braucht OP bzw. Cheats
            String effect = r == 0 ? "resistance" : "night_vision";
            mc.player.connection.sendCommand(now
                    ? "effect give @s minecraft:" + effect + " infinite 4 true"
                    : "effect clear @s minecraft:" + effect);
        }
        if (c == 1) reported.clear();
        ticks = 0;
    }

    private void scanOres(Minecraft mc) {
        BlockPos p = mc.player.blockPosition();
        for (BlockPos pos : BlockPos.betweenClosed(p.offset(-radius, -radius, -radius), p.offset(radius, radius, radius))) {
            BlockState s = mc.level.getBlockState(pos);
            int color = 0;
            if (diamond && (s.is(Blocks.DIAMOND_ORE) || s.is(Blocks.DEEPSLATE_DIAMOND_ORE))) color = 0xFF00FFFF;
            else if (debris && s.is(Blocks.ANCIENT_DEBRIS)) color = 0xFFFF6600;
            else if (emerald && (s.is(Blocks.EMERALD_ORE) || s.is(Blocks.DEEPSLATE_EMERALD_ORE))) color = 0xFF00FF00;
            else if (iron && (s.is(Blocks.IRON_ORE) || s.is(Blocks.DEEPSLATE_IRON_ORE))) color = 0xFFD8AF93;
            else if (gold && (s.is(Blocks.GOLD_ORE) || s.is(Blocks.DEEPSLATE_GOLD_ORE))) color = 0xFFFFD700;
            if (color != 0) ores.add(new Mark(pos.immutable(), color));
        }
    }

    private void scanChunks(Minecraft mc) {
        ChunkPos center = mc.player.chunkPosition();
        int range = mc.options.renderDistance().get();
        for (int x = center.x() - range; x <= center.x() + range; x++) {
            for (int z = center.z() - range; z <= center.z() + range; z++) {
                LevelChunk chunk = mc.level.getChunkSource().getChunkNow(x, z);
                if (chunk == null) continue;
                int containers = 0, living = 0;
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (be instanceof ChestBlockEntity || be instanceof BarrelBlockEntity
                            || be instanceof ShulkerBoxBlockEntity) {
                        containers++;
                        storage.add(new Mark(be.getBlockPos(), 0xFFFFFF00));
                    } else if (be instanceof BrewingStandBlockEntity || be instanceof AbstractFurnaceBlockEntity) {
                        living++;
                    }
                }
                String at = " bei X=" + (x * 16 + 8) + " Z=" + (z * 16 + 8);
                if (on[1][0] && containers >= stashMin) report(mc, "Stash" + at);
                if (on[1][1] && containers >= baseMin && living >= baseMin) report(mc, "Base" + at);
            }
        }
    }

    private void report(Minecraft mc, String text) {
        if (!reported.add(text)) return;
        mc.player.sendSystemMessage(Component.literal("§b[Ik] §f" + text));
        if (!save) return;
        try {
            Files.writeString(mc.gameDirectory.toPath().resolve("ik-stashes.txt"),
                    text + System.lineSeparator(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            mc.player.sendSystemMessage(Component.literal("Konnte Fund nicht speichern"));
        }
    }

    private class Menu extends Screen {
        Menu() { super(Component.literal("Ik Client")); }

        private int left(int c) { return width / 2 - 208 + c * 84; }

        @Override
        protected void init() {
            for (int c = 0; c < 4; c++) {
                for (int r = 0; r < 2; r++) {
                    int col = c, row = r;
                    add(c, r, (on[c][r] ? "§a" : "§7") + MODULES[c][r], () -> toggle(minecraft, col, row));
                }
            }
            add(4, 0, "Flugtempo " + speed, () -> speed = speed % 5 + 1);
            add(4, 1, "Radius " + radius, () -> radius = radius >= 48 ? 16 : radius + 8);
            add(4, 2, "Stash ab " + stashMin, () -> stashMin = stashMin >= 20 ? 4 : stashMin + 4);
            add(4, 3, "Base ab " + baseMin, () -> baseMin = baseMin % 4 + 1);
            add(4, 4, flag("Diamant", diamond), () -> diamond = !diamond);
            add(4, 5, flag("Schrott", debris), () -> debris = !debris);
            add(4, 6, flag("Smaragd", emerald), () -> emerald = !emerald);
            add(4, 7, flag("Eisen", iron), () -> iron = !iron);
            add(4, 8, flag("Gold", gold), () -> gold = !gold);
            add(4, 9, flag("Speichern", save), () -> save = !save);
        }

        private String flag(String name, boolean value) { return (value ? "§a" : "§7") + name; }

        private void add(int c, int r, String label, Runnable action) {
            addRenderableWidget(Button.builder(Component.literal(label), b -> {
                action.run();
                ticks = 0;
                rebuildWidgets();
            }).bounds(left(c) + 1, 34 + r * 19, 78, 18).build());
        }

        @Override
        public void extractRenderState(GuiGraphicsExtractor g) {
            for (int c = 0; c < 5; c++) {
                int rows = c == 4 ? 10 : 2;
                g.fill(left(c), 20, left(c) + 80, 34 + rows * 19, 0xE0141418);
                g.fill(left(c), 20, left(c) + 80, 33, 0xFF913DE2);
                g.centeredText(font, TITLES[c], left(c) + 40, 23, 0xFFFFFFFF);
            }
            super.extractRenderState(g);
        }

        @Override
        public boolean isPauseScreen() { return false; }
    }
}
